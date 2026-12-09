package com.reveila.spring.service;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.management.ManagementFactory;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.reveila.system.Constants;
import com.reveila.system.Reveila;

import jakarta.annotation.PreDestroy;

/**
 * Server-side local GGUF model downloader and llama-server lifecycle manager.
 * Powers the Aegin Web UI so headless Reveila servers support the same
 * model catalog, custom GGUF downloads, runtime installation, and local inference
 * management as Aegin Desktop.
 */
@Service
public class ServerLocalModelManager {

    private static final String LLAMA_HOST = "127.0.0.1";
    private static final int LLAMA_PORT = 8888;
    private static final int BUFFER_SIZE = 256 * 1024;
    private static final long MIN_GGUF_BYTES = 1024L;

    private final Reveila reveila;
    private final ObjectMapper mapper = new ObjectMapper();
    private final ExecutorService downloadExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "reveila-server-model-downloader");
        t.setDaemon(true);
        return t;
    });
    private final ExecutorService logExecutor = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "reveila-server-llama-log");
        t.setDaemon(true);
        return t;
    });

    private final AtomicBoolean pauseRequested = new AtomicBoolean(false);
    private final AtomicBoolean cancelRequested = new AtomicBoolean(false);
    private final AtomicReference<Map<String, Object>> downloadState = new AtomicReference<>(defaultIdleState());
    private volatile Future<?> activeDownloadFuture;
    private volatile String activeModelName = "";
    private volatile File activeTargetFile;

    private final Object llamaLock = new Object();
    private volatile Process llamaProcess;
    private volatile String activeLlamaModelPath;

    public ServerLocalModelManager(Reveila reveila) {
        this.reveila = reveila;
    }

    private static Map<String, Object> defaultIdleState() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("status", "IDLE");
        m.put("modelName", "");
        m.put("downloadedBytes", 0L);
        m.put("totalBytes", 0L);
        m.put("percent", 0);
        m.put("sourceUrl", "");
        m.put("message", "");
        return m;
    }

    public File resolveSystemHome() {
        try {
            if (reveila != null && reveila.getSystemContext() != null && reveila.getSystemContext().getProperties() != null) {
                String p = reveila.getSystemContext().getProperties().getProperty(Constants.SYSTEM_HOME);
                if (p != null && !p.isBlank()) return new File(p);
            }
        } catch (Exception ignored) {
        }
        String prop = System.getProperty("system.home");
        if (prop != null && !prop.isBlank()) return new File(prop);
        String env = System.getenv("REVEILA_HOME");
        if (env != null && !env.isBlank()) return new File(env);
        return new File(System.getProperty("user.dir"));
    }

    public File resolveModelsDir() {
        File dir = new File(resolveSystemHome(), "models");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    public Map<String, Object> getEngineStatus() {
        Map<String, Object> status = new LinkedHashMap<>();
        boolean running = reveila != null && reveila.isRunning();
        status.put("initialized", running);
        status.put("status", running ? "ONLINE" : "INITIALIZING_CORE");
        status.put("platform", "Headless Server (" + System.getProperty("os.name", "JVM") + ")");
        status.put("storageMountPath", resolveSystemHome().getAbsolutePath());
        return status;
    }

    public List<Map<String, Object>> getCatalogForServer() {
        List<Map<String, Object>> result = new ArrayList<>();
        try {
            JsonNode manifest = readManifestJson();
            JsonNode models = manifest.path("models");
            if (models.isArray()) {
                for (JsonNode entry : models) {
                    JsonNode targets = entry.path("targets");
                    boolean supportsDesktop = true;
                    if (targets.isArray() && !targets.isEmpty()) {
                        supportsDesktop = false;
                        for (JsonNode t : targets) {
                            String v = t.asText("");
                            if (v.equalsIgnoreCase("desktop") || v.equalsIgnoreCase("server") || v.equalsIgnoreCase("all")) {
                                supportsDesktop = true;
                                break;
                            }
                        }
                    }
                    if (supportsDesktop) {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> map = mapper.convertValue(entry, Map.class);
                        result.add(map);
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return result;
    }

    public Map<String, Object> getCapabilities() {
        File systemHome = resolveSystemHome();
        File modelsDir = resolveModelsDir();
        double totalRamGb = detectTotalRamGb();
        double freeDiskGb = modelsDir.getUsableSpace() / (1024.0 * 1024.0 * 1024.0);
        int cpuCores = Runtime.getRuntime().availableProcessors();
        boolean runtimeAvailable = isLlamaRuntimeAvailable(systemHome);

        List<String> staged = new ArrayList<>();
        File[] files = modelsDir.listFiles((d, n) -> n.toLowerCase(Locale.ROOT).endsWith(".gguf"));
        if (files != null) {
            Arrays.sort(files);
            for (File f : files) {
                if (hasValidGgufHeader(f)) staged.add(f.getName());
            }
        }

        String recModel;
        int recSizeMb;
        String tier;
        if (totalRamGb >= 23.0) {
            recModel = "qwen2.5-14b-instruct-q4_k_m.gguf";
            recSizeMb = 8570;
            tier = "POWER SERVER (24 GB+ RAM)";
        } else if (totalRamGb >= 11.5) {
            recModel = "qwen2.5-7b-instruct-q4_k_m.gguf";
            recSizeMb = 4470;
            tier = "STANDARD SERVER (12 – 24 GB RAM)";
        } else if (totalRamGb >= 7.6) {
            recModel = "qwen2.5-3b-instruct-q4_k_m.gguf";
            recSizeMb = 2010;
            tier = "LIGHT SERVER (8 – 12 GB RAM)";
        } else {
            recModel = "gemma-2-2b-it-Q4_K_M.gguf";
            recSizeMb = 1630;
            tier = "ENTRY SERVER (6 – 8 GB RAM)";
        }

        String summary = runtimeAvailable
                ? "Headless server ready for local GGUF inference (" + Math.round(totalRamGb) + " GB RAM, " + cpuCores + " cores)."
                : "Local GGUF runtime (llama-server) is not installed yet on this server. Click Install On-Device AI Runtime (llama-server) or connect a Self-Hosted / Cloud AI.";

        Map<String, Object> cap = new LinkedHashMap<>();
        cap.put("totalRamGb", Math.round(totalRamGb * 10.0) / 10.0);
        cap.put("availableRamGb", Math.round(totalRamGb * 0.5 * 10.0) / 10.0);
        cap.put("isLowMemory", totalRamGb < 6.0);
        cap.put("freeDiskGb", Math.round(freeDiskGb * 10.0) / 10.0);
        cap.put("hasEnoughStorage", freeDiskGb >= (recSizeMb / 1024.0) + 1.5);
        cap.put("gpuVramGb", 0.0);
        cap.put("gpuName", "");
        cap.put("hasDiscreteGpu", false);
        cap.put("hasUnifiedMemoryGpu", false);
        cap.put("cpuCores", cpuCores);
        cap.put("cpuAbi", System.getProperty("os.arch", "x86_64"));
        cap.put("supportsSimdDotProd", true);
        cap.put("supportsFp16", true);
        cap.put("supportsVulkanCompute", false);
        cap.put("hardwareTier", tier);
        cap.put("recommendedModel", recModel);
        cap.put("recommendedModelSizeMb", recSizeMb);
        cap.put("downgradedReason", "");
        cap.put("canRunLocalGguf", runtimeAvailable && totalRamGb >= 5.5);
        cap.put("modelsStagingPath", modelsDir.getAbsolutePath());
        cap.put("stagedModels", staged);
        cap.put("statusSummary", summary);
        return cap;
    }

    public Map<String, Object> checkModelAvailability(String modelName) {
        JsonNode manifest = readManifestJson();
        JsonNode entry = resolveManifestEntry(manifest, modelName);
        String effectiveName = (modelName != null && !modelName.isBlank())
                ? modelName.trim()
                : (entry != null ? effectiveFilename(entry) : "qwen2.5-7b-instruct-q4_k_m.gguf");
        File modelsDir = resolveModelsDir();
        File exact = new File(modelsDir, effectiveName);
        File matched = null;
        if (hasValidGgufHeader(exact)) {
            matched = exact;
        } else {
            File[] list = modelsDir.listFiles((d, n) -> n.equalsIgnoreCase(effectiveName));
            if (list != null) {
                for (File f : list) {
                    if (hasValidGgufHeader(f)) {
                        matched = f;
                        break;
                    }
                }
            }
        }
        File partFile = new File(modelsDir, effectiveName + ".part");
        long partialBytes = partFile.exists() ? partFile.length() : 0L;
        String downloadUrl = entry != null ? buildManifestDownloadUrl(manifest, entry) : "";
        long approxBytes = entry != null ? entry.path("approxSizeBytes").asLong(0L) : 0L;

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("modelName", effectiveName);
        res.put("existsLocally", matched != null && matched.exists());
        res.put("localPath", matched != null ? matched.getAbsolutePath() : "");
        res.put("partialBytes", partialBytes);
        res.put("downloadUrl", downloadUrl);
        res.put("approxSizeBytes", approxBytes);
        res.put("availableStorageBytes", modelsDir.getUsableSpace());
        res.put("sha256", entry != null ? entry.path("sha256").asText("") : "");
        res.put("isWifiConnected", true);
        res.put("isMeteredNetwork", false);
        res.put("requiresAuthToken", entry != null && entry.path("requiresAuthToken").asBoolean(false));
        return res;
    }

    public synchronized boolean startManifestDownload(String modelName, boolean deleteExistingModels) {
        Map<String, Object> check = checkModelAvailability(modelName);
        String effectiveName = String.valueOf(check.get("modelName"));
        String downloadUrl = String.valueOf(check.get("downloadUrl"));
        long approxBytes = ((Number) check.get("approxSizeBytes")).longValue();
        if (downloadUrl == null || downloadUrl.isBlank()) {
            updateDownloadState("FAILED", effectiveName, 0L, approxBytes, 0, "", "No download URL found in manifest for " + effectiveName);
            return false;
        }
        return startDownloadAsync(effectiveName, downloadUrl, approxBytes, deleteExistingModels);
    }

    public synchronized boolean startCustomDownload(String rawUrl, String filename, boolean deleteExistingModels) {
        if (rawUrl == null || rawUrl.isBlank() || filename == null || filename.isBlank()) {
            updateDownloadState("FAILED", "", 0L, 0L, 0, "", "Invalid custom GGUF URL or filename.");
            return false;
        }
        String safeName = filename.trim().replaceAll("[^A-Za-z0-9._-]", "_");
        if (!safeName.toLowerCase(Locale.ROOT).endsWith(".gguf") || safeName.contains("..") || safeName.startsWith(".")) {
            updateDownloadState("FAILED", safeName, 0L, 0L, 0, rawUrl, "Filename must end with .gguf.");
            return false;
        }
        return startDownloadAsync(safeName, rawUrl.trim(), 0L, deleteExistingModels);
    }

    private synchronized boolean startDownloadAsync(String modelName, String downloadUrl, long approxSizeBytes, boolean deleteExistingModels) {
        if (activeDownloadFuture != null && !activeDownloadFuture.isDone()) {
            return false;
        }
        pauseRequested.set(false);
        cancelRequested.set(false);
        activeModelName = modelName;
        File modelsDir = resolveModelsDir();
        File targetFile = new File(modelsDir, modelName);
        activeTargetFile = targetFile;

        updateDownloadState("DOWNLOADING", modelName, 0L, approxSizeBytes, 0, downloadUrl, "Starting download for " + modelName + "...");

        activeDownloadFuture = downloadExecutor.submit(() -> {
            File partFile = new File(targetFile.getAbsolutePath() + ".part");
            try {
                if (hasValidGgufHeader(targetFile)) {
                    onDownloadSucceeded(modelsDir, targetFile, modelName, downloadUrl, deleteExistingModels);
                    return;
                }
                long existingBytes = partFile.exists() ? partFile.length() : 0L;
                HttpURLConnection conn = openFollowingRedirects(downloadUrl, existingBytes);
                int code = conn.getResponseCode();
                boolean append = (code == 206 && existingBytes > 0L);
                if (code == 416) {
                    // Range not satisfiable: restart from 0
                    conn.disconnect();
                    partFile.delete();
                    existingBytes = 0L;
                    conn = openFollowingRedirects(downloadUrl, 0L);
                    code = conn.getResponseCode();
                    append = false;
                }
                if (code < 200 || code >= 300) {
                    String err = "Download failed (HTTP " + code + ") from " + downloadUrl;
                    conn.disconnect();
                    updateDownloadState("FAILED", modelName, existingBytes, approxSizeBytes, 0, downloadUrl, err);
                    return;
                }

                long contentLen = conn.getContentLengthLong();
                long totalBytes = (contentLen > 0L)
                        ? (append ? existingBytes + contentLen : contentLen)
                        : approxSizeBytes;
                long downloaded = append ? existingBytes : 0L;
                long lastEmit = 0L;

                try (InputStream in = new BufferedInputStream(conn.getInputStream(), BUFFER_SIZE);
                     FileOutputStream out = new FileOutputStream(partFile, append)) {
                    byte[] buf = new byte[BUFFER_SIZE];
                    int read;
                    while ((read = in.read(buf)) != -1) {
                        if (cancelRequested.get()) {
                            out.flush();
                            out.close();
                            partFile.delete();
                            updateDownloadState("CANCELLED", modelName, 0L, totalBytes, 0, downloadUrl, "Download cancelled.");
                            return;
                        }
                        if (pauseRequested.get()) {
                            out.flush();
                            int pct = totalBytes > 0L ? (int) Math.min(99L, (downloaded * 100L) / totalBytes) : 0;
                            updateDownloadState("PAUSED", modelName, downloaded, totalBytes, pct, downloadUrl,
                                    "Paused at " + (downloaded / (1024 * 1024)) + " MB (.part kept for resume).");
                            return;
                        }
                        out.write(buf, 0, read);
                        downloaded += read;
                        long now = System.currentTimeMillis();
                        if (now - lastEmit >= 500L) {
                            lastEmit = now;
                            int pct = totalBytes > 0L ? (int) Math.min(99L, (downloaded * 100L) / totalBytes) : 0;
                            updateDownloadState("DOWNLOADING", modelName, downloaded, totalBytes, pct, downloadUrl,
                                    "Downloading " + modelName + "...");
                        }
                    }
                    out.flush();
                } finally {
                    conn.disconnect();
                }

                updateDownloadState("VERIFYING", modelName, downloaded, downloaded, 99, downloadUrl, "Verifying GGUF header...");
                if (!hasValidGgufHeader(partFile)) {
                    partFile.delete();
                    updateDownloadState("FAILED", modelName, 0L, totalBytes, 0, downloadUrl,
                            "Downloaded file is not a valid GGUF binary (invalid GGUF header).");
                    return;
                }

                Files.move(partFile.toPath(), targetFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
                onDownloadSucceeded(modelsDir, targetFile, modelName, downloadUrl, deleteExistingModels);
            } catch (Exception e) {
                if (cancelRequested.get()) {
                    partFile.delete();
                    updateDownloadState("CANCELLED", modelName, 0L, approxSizeBytes, 0, downloadUrl, "Download cancelled.");
                } else if (pauseRequested.get()) {
                    long partial = partFile.exists() ? partFile.length() : 0L;
                    updateDownloadState("PAUSED", modelName, partial, approxSizeBytes, 0, downloadUrl, "Download paused.");
                } else {
                    long partial = partFile.exists() ? partFile.length() : 0L;
                    updateDownloadState("FAILED", modelName, partial, approxSizeBytes, 0, downloadUrl,
                            e.getMessage() != null ? e.getMessage() : "Download failed.");
                }
            }
        });
        return true;
    }

    private void onDownloadSucceeded(File modelsDir, File targetFile, String modelName, String downloadUrl, boolean deleteExistingModels) {
        if (deleteExistingModels) {
            File[] existing = modelsDir.listFiles();
            if (existing != null) {
                for (File f : existing) {
                    String n = f.getName();
                    if (n.equalsIgnoreCase(modelName)) continue;
                    if (n.toLowerCase(Locale.ROOT).endsWith(".gguf") || n.toLowerCase(Locale.ROOT).endsWith(".gguf.part")) {
                        f.delete();
                    }
                }
            }
        }
        long finalLen = targetFile.length();
        updateDownloadState("COMPLETED", modelName, finalLen, finalLen, 100, downloadUrl,
                modelName + " downloaded and verified at " + targetFile.getAbsolutePath());
        if (isLlamaRuntimeAvailable(resolveSystemHome())) {
            startOrReloadLlamaServer(targetFile, true);
        }
    }

    public void pauseDownload() {
        pauseRequested.set(true);
    }

    public void cancelDownload(String modelName) {
        cancelRequested.set(true);
        pauseRequested.set(false);
        String name = (modelName != null && !modelName.isBlank()) ? modelName : activeModelName;
        if (name != null && !name.isBlank()) {
            new File(resolveModelsDir(), name + ".part").delete();
        }
        if (activeTargetFile != null) {
            new File(activeTargetFile.getAbsolutePath() + ".part").delete();
        }
        updateDownloadState("CANCELLED", name != null ? name : "", 0L, 0L, 0, "", "Download cancelled.");
    }

    public Map<String, Object> getDownloadState() {
        return downloadState.get();
    }

    public Map<String, Object> installLlamaRuntime(boolean forceReinstall) {
        File systemHome = resolveSystemHome();
        if (!forceReinstall && findLlamaExecutable(systemHome) != null) {
            return Map.of("ok", true, "message", "Local AI runtime (llama-server) is already installed.");
        }
        if (forceReinstall) {
            stopLlamaServer();
        }

        String osName = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        boolean isWin = osName.contains("win");
        boolean isMac = osName.contains("mac");
        boolean isArm = arch.contains("aarch64") || arch.contains("arm64");

        List<List<String>> matchers = new ArrayList<>();
        if (isWin && isArm) {
            matchers.add(List.of("win", "cpu", "arm64", ".zip"));
            matchers.add(List.of("win", "arm64", ".zip"));
        } else if (isWin) {
            matchers.add(List.of("win", "cpu", "x64", ".zip"));
            matchers.add(List.of("win", "vulkan", "x64", ".zip"));
            matchers.add(List.of("win", "x64", ".zip"));
        } else if (isMac && isArm) {
            matchers.add(List.of("macos", "arm64", ".tar.gz"));
            matchers.add(List.of("macos", "arm64", ".zip"));
        } else if (isMac) {
            matchers.add(List.of("macos", "x64", ".tar.gz"));
            matchers.add(List.of("macos", "x64", ".zip"));
        } else if (isArm) {
            matchers.add(List.of("ubuntu", "arm64", ".tar.gz"));
            matchers.add(List.of("linux", "arm64", ".tar.gz"));
        } else {
            matchers.add(List.of("ubuntu", "x64", ".tar.gz"));
            matchers.add(List.of("linux", "x64", ".tar.gz"));
        }

        try {
            HttpURLConnection apiConn = (HttpURLConnection) URI.create("https://api.github.com/repos/ggml-org/llama.cpp/releases?per_page=10").toURL().openConnection();
            apiConn.setRequestProperty("Accept", "application/vnd.github+json");
            apiConn.setRequestProperty("User-Agent", "Reveila-Server/1.0");
            apiConn.setConnectTimeout(15_000);
            apiConn.setReadTimeout(20_000);
            int code = apiConn.getResponseCode();
            if (code < 200 || code >= 300) {
                apiConn.disconnect();
                return Map.of("ok", false, "message", "Could not reach llama.cpp releases (HTTP " + code + ").");
            }
            JsonNode releases = mapper.readTree(apiConn.getInputStream());
            apiConn.disconnect();

            String chosenUrl = null;
            String chosenName = null;
            String chosenTag = "";
            for (JsonNode rel : releases) {
                JsonNode assets = rel.path("assets");
                if (!assets.isArray()) continue;
                for (List<String> tokens : matchers) {
                    for (JsonNode asset : assets) {
                        String name = asset.path("name").asText("");
                        String lower = name.toLowerCase(Locale.ROOT);
                        if (lower.contains("cudart") || lower.contains("xcframework") || lower.contains("source")) continue;
                        boolean allMatch = true;
                        for (String tok : tokens) {
                            if (!lower.contains(tok)) {
                                allMatch = false;
                                break;
                            }
                        }
                        if (allMatch) {
                            chosenUrl = asset.path("browser_download_url").asText("");
                            chosenName = name;
                            chosenTag = rel.path("tag_name").asText("");
                            break;
                        }
                    }
                    if (chosenUrl != null && !chosenUrl.isBlank()) break;
                }
                if (chosenUrl != null && !chosenUrl.isBlank()) break;
            }

            if (chosenUrl == null || chosenUrl.isBlank()) {
                return Map.of("ok", false, "message", "No prebuilt llama-server archive found for " + osName + " / " + arch + ".");
            }

            boolean isTarGz = chosenName.toLowerCase(Locale.ROOT).endsWith(".tar.gz");
            File tempArchive = new File(systemHome, isTarGz ? "temp/llama-server-download.tar.gz" : "temp/llama-server-download.zip");
            tempArchive.getParentFile().mkdirs();
            HttpURLConnection dlConn = openFollowingRedirects(chosenUrl, 0L);
            try (InputStream in = dlConn.getInputStream(); FileOutputStream out = new FileOutputStream(tempArchive)) {
                in.transferTo(out);
            } finally {
                dlConn.disconnect();
            }

            File binDir = new File(systemHome, "bin");
            binDir.mkdirs();
            boolean extractedServer = isTarGz ? extractTarGz(tempArchive, binDir) : extractZip(tempArchive, binDir);
            tempArchive.delete();
            if (!extractedServer || findLlamaExecutable(systemHome) == null) {
                return Map.of("ok", false, "message", "Archive '" + chosenName + "' did not contain a runnable llama-server binary.");
            }
            return Map.of("ok", true, "message", "Installed llama-server (" + chosenTag + ") into " + binDir.getAbsolutePath());
        } catch (Exception e) {
            return Map.of("ok", false, "message", "Failed to install llama-server: " + e.getMessage());
        }
    }

    public boolean ensureLlamaServerReady(String preferredModelName) {
        if (isLlamaHealthy(1000)) return true;
        File systemHome = resolveSystemHome();
        if (!isLlamaRuntimeAvailable(systemHome)) return false;

        File modelsDir = resolveModelsDir();
        File modelFile = null;
        if (preferredModelName != null && !preferredModelName.isBlank()) {
            File candidate = new File(modelsDir, preferredModelName.trim());
            if (hasValidGgufHeader(candidate)) modelFile = candidate;
        }
        if (modelFile == null) {
            File[] files = modelsDir.listFiles((d, n) -> n.toLowerCase(Locale.ROOT).endsWith(".gguf"));
            if (files != null) {
                for (File f : files) {
                    if (hasValidGgufHeader(f)) {
                        modelFile = f;
                        break;
                    }
                }
            }
        }
        if (modelFile == null) return false;
        return startOrReloadLlamaServer(modelFile, false);
    }

    public boolean startOrReloadLlamaServer(File modelFile, boolean forceReload) {
        if (modelFile == null || !modelFile.isFile() || !hasValidGgufHeader(modelFile)) return false;
        synchronized (llamaLock) {
            if (!forceReload && llamaProcess != null && llamaProcess.isAlive()
                    && modelFile.getAbsolutePath().equalsIgnoreCase(activeLlamaModelPath)
                    && isLlamaHealthy(1000)) {
                return true;
            }
            File exe = findLlamaExecutable(resolveSystemHome());
            if (exe == null) {
                return isLlamaHealthy(1000);
            }
            stopLlamaLocked();

            int threads = Math.max(2, Math.min(8, Runtime.getRuntime().availableProcessors()));
            boolean isLargeModel = modelFile.length() > 15L * 1024L * 1024L * 1024L;
            long timeoutMs = isLargeModel ? 180_000L : 60_000L;
            boolean wantsLazyMode = modelFile.getName().toLowerCase(Locale.ROOT).contains("qwen4");

            List<String> baseCmd = List.of(
                    exe.getAbsolutePath(),
                    "-m", modelFile.getAbsolutePath(),
                    "--host", LLAMA_HOST,
                    "--port", String.valueOf(LLAMA_PORT),
                    "-c", "4096",
                    "--parallel", "1",
                    "-t", String.valueOf(threads)
            );
            if (wantsLazyMode) {
                List<String> lazyCmd = new ArrayList<>(baseCmd);
                lazyCmd.add("--lazy-mode");
                lazyCmd.add("auto");
                if (launchAndAwaitLlama(exe, modelFile, lazyCmd, timeoutMs)) return true;
                stopLlamaLocked();
            }
            return launchAndAwaitLlama(exe, modelFile, baseCmd, timeoutMs);
        }
    }

    private boolean launchAndAwaitLlama(File exe, File modelFile, List<String> cmd, long timeoutMs) {
        try {
            Process proc = new ProcessBuilder(cmd)
                    .directory(exe.getParentFile())
                    .redirectErrorStream(true)
                    .start();
            llamaProcess = proc;
            activeLlamaModelPath = modelFile.getAbsolutePath();
            logExecutor.execute(() -> {
                try (BufferedReader r = new BufferedReader(new InputStreamReader(proc.getInputStream()))) {
                    while (r.readLine() != null) {
                        // drain output
                    }
                } catch (Exception ignored) {
                }
            });
            long deadline = System.currentTimeMillis() + timeoutMs;
            while (System.currentTimeMillis() < deadline) {
                if (!proc.isAlive()) {
                    activeLlamaModelPath = null;
                    return false;
                }
                if (isLlamaHealthy(1000)) return true;
                Thread.sleep(300);
            }
            return isLlamaHealthy(1000);
        } catch (Exception e) {
            stopLlamaLocked();
            return false;
        }
    }

    public List<Map<String, Object>> detectLocalLlmApps() {
        List<Map<String, Object>> found = new ArrayList<>();
        // Probe Ollama (:11434) and LM Studio (:1234)
        probeOpenAiApp(found, "Ollama", "http://127.0.0.1:11434/api/tags", "http://127.0.0.1:11434/v1/chat/completions", "models", "name");
        probeOpenAiApp(found, "LM Studio", "http://127.0.0.1:1234/v1/models", "http://127.0.0.1:1234/v1/chat/completions", "data", "id");
        return found;
    }

    private void probeOpenAiApp(List<Map<String, Object>> found, String name, String probeUrl, String chatEndpoint, String arrayField, String idField) {
        try {
            HttpURLConnection conn = (HttpURLConnection) URI.create(probeUrl).toURL().openConnection();
            conn.setConnectTimeout(600);
            conn.setReadTimeout(800);
            if (conn.getResponseCode() >= 200 && conn.getResponseCode() < 300) {
                JsonNode root = mapper.readTree(conn.getInputStream());
                List<String> models = new ArrayList<>();
                JsonNode arr = root.path(arrayField);
                if (arr.isArray()) {
                    for (JsonNode n : arr) {
                        String id = n.path(idField).asText("");
                        if (!id.isBlank()) models.add(id);
                    }
                }
                Map<String, Object> app = new LinkedHashMap<>();
                app.put("appName", name);
                app.put("endpoint", chatEndpoint);
                app.put("models", models);
                found.add(app);
            }
            conn.disconnect();
        } catch (Exception ignored) {
        }
    }

    @PreDestroy
    public void stopLlamaServer() {
        synchronized (llamaLock) {
            stopLlamaLocked();
        }
    }

    private void stopLlamaLocked() {
        if (llamaProcess != null) {
            try {
                llamaProcess.destroy();
            } catch (Exception ignored) {
            }
            llamaProcess = null;
        }
        activeLlamaModelPath = null;
    }

    private boolean isLlamaRuntimeAvailable(File systemHome) {
        return isLlamaHealthy(600) || findLlamaExecutable(systemHome) != null;
    }

    private boolean isLlamaHealthy(int timeoutMs) {
        try {
            HttpURLConnection conn = (HttpURLConnection) URI.create("http://" + LLAMA_HOST + ":" + LLAMA_PORT + "/health").toURL().openConnection();
            conn.setConnectTimeout(timeoutMs);
            conn.setReadTimeout(timeoutMs);
            int code = conn.getResponseCode();
            conn.disconnect();
            return code >= 200 && code < 300;
        } catch (Exception e) {
            return false;
        }
    }

    private File findLlamaExecutable(File systemHome) {
        boolean isWin = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        List<String> names = isWin ? List.of("llama-server.exe", "llama-server") : List.of("llama-server");
        File binDir = new File(systemHome, "bin");
        for (String name : names) {
            File f = new File(binDir, name);
            if (f.isFile() && (isWin || f.canExecute())) return f;
        }
        String pathEnv = System.getenv("PATH");
        if (pathEnv != null) {
            for (String dir : pathEnv.split(File.pathSeparator)) {
                for (String name : names) {
                    File f = new File(dir, name);
                    if (f.isFile() && (isWin || f.canExecute())) return f;
                }
            }
        }
        return null;
    }

    private boolean extractZip(File archive, File binDir) throws Exception {
        boolean foundServer = false;
        try (ZipInputStream zis = new ZipInputStream(new FileInputStream(archive))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (entry.isDirectory()) continue;
                String baseName = new File(entry.getName()).getName();
                String lower = baseName.toLowerCase(Locale.ROOT);
                boolean isServer = lower.equals("llama-server.exe") || lower.equals("llama-server");
                boolean isLib = lower.endsWith(".dll") || lower.endsWith(".so") || lower.contains(".so.") || lower.endsWith(".dylib") || lower.endsWith(".metal");
                if (isServer || isLib) {
                    File dst = new File(binDir, baseName);
                    try (FileOutputStream out = new FileOutputStream(dst)) {
                        zis.transferTo(out);
                    }
                    if (isServer) {
                        dst.setExecutable(true);
                        foundServer = true;
                    }
                }
            }
        }
        return foundServer;
    }

    private boolean extractTarGz(File archive, File binDir) throws Exception {
        boolean foundServer = false;
        try (TarArchiveInputStream tis = new TarArchiveInputStream(new GZIPInputStream(new FileInputStream(archive)))) {
            TarArchiveEntry entry;
            while ((entry = tis.getNextEntry()) != null) {
                if (!entry.isFile()) continue;
                String baseName = new File(entry.getName()).getName();
                String lower = baseName.toLowerCase(Locale.ROOT);
                boolean isServer = lower.equals("llama-server");
                boolean isLib = lower.endsWith(".so") || lower.contains(".so.") || lower.endsWith(".dylib") || lower.endsWith(".metal");
                if (isServer || isLib) {
                    File dst = new File(binDir, baseName);
                    try (FileOutputStream out = new FileOutputStream(dst)) {
                        tis.transferTo(out);
                    }
                    if (isServer) {
                        dst.setExecutable(true);
                        foundServer = true;
                    }
                }
            }
        }
        return foundServer;
    }

    private HttpURLConnection openFollowingRedirects(String urlStr, long rangeStart) throws Exception {
        String current = urlStr;
        for (int hops = 0; hops < 8; hops++) {
            HttpURLConnection conn = (HttpURLConnection) URI.create(current).toURL().openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(20_000);
            conn.setReadTimeout(60_000);
            conn.setRequestProperty("User-Agent", "Reveila-Server-Downloader/1.0");
            if (rangeStart > 0L) {
                conn.setRequestProperty("Range", "bytes=" + rangeStart + "-");
            }
            int code = conn.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (loc == null || loc.isBlank()) throw new IllegalStateException("Redirect missing Location header");
                current = URI.create(current).resolve(loc).toString();
                continue;
            }
            return conn;
        }
        throw new IllegalStateException("Too many redirects downloading " + urlStr);
    }

    private void updateDownloadState(String status, String modelName, long downloadedBytes, long totalBytes, int percent, String sourceUrl, String message) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("status", status);
        m.put("modelName", modelName);
        m.put("downloadedBytes", downloadedBytes);
        m.put("totalBytes", totalBytes);
        m.put("percent", percent);
        m.put("sourceUrl", sourceUrl);
        m.put("message", message);
        downloadState.set(m);
    }

    private JsonNode readManifestJson() {
        try {
            File f = new File(resolveModelsDir(), "manifest.json");
            if (f.isFile()) {
                return mapper.readTree(Files.readString(f.toPath(), StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) {
        }
        return mapper.createObjectNode();
    }

    private JsonNode resolveManifestEntry(JsonNode manifest, String modelNameOrId) {
        if (modelNameOrId == null || modelNameOrId.isBlank()) return null;
        String target = modelNameOrId.trim();
        String targetNoExt = target.replaceAll("(?i)\\.gguf$", "");
        JsonNode models = manifest.path("models");
        if (models.isArray()) {
            for (JsonNode entry : models) {
                String fname = effectiveFilename(entry);
                String mid = entry.path("modelId").asText("");
                if (fname.equalsIgnoreCase(target) || mid.equalsIgnoreCase(target)
                        || mid.equalsIgnoreCase(targetNoExt)
                        || fname.replaceAll("(?i)\\.gguf$", "").equalsIgnoreCase(targetNoExt)) {
                    return entry;
                }
            }
        }
        return null;
    }

    private String effectiveFilename(JsonNode entry) {
        String fn = entry.path("filename").asText("");
        if (!fn.isBlank()) return fn;
        String repoPath = entry.path("repoPath").asText("");
        if (!repoPath.isBlank()) {
            int slash = repoPath.lastIndexOf('/');
            String tail = slash >= 0 ? repoPath.substring(slash + 1) : repoPath;
            int q = tail.indexOf('?');
            if (q >= 0) tail = tail.substring(0, q);
            if (!tail.isBlank()) return tail;
        }
        String mid = entry.path("modelId").asText("");
        return mid.toLowerCase(Locale.ROOT).endsWith(".gguf") ? mid : mid + ".gguf";
    }

    private String buildManifestDownloadUrl(JsonNode manifest, JsonNode entry) {
        String repoPath = entry.path("repoPath").asText("").trim();
        if (repoPath.isEmpty()) return "";
        String raw;
        if (repoPath.startsWith("http://") || repoPath.startsWith("https://")) {
            raw = repoPath;
        } else {
            String base = manifest.path("downloadBaseUrl").asText("https://huggingface.co").trim().replaceAll("/+$", "");
            raw = base + "/" + repoPath.replaceAll("^/+", "");
        }
        if (raw.toLowerCase(Locale.ROOT).contains("huggingface.co") && !raw.contains("download=")) {
            raw = raw.contains("?") ? raw + "&download=true" : raw + "?download=true";
        }
        return raw;
    }

    private boolean hasValidGgufHeader(File file) {
        if (file == null || !file.isFile() || file.length() <= MIN_GGUF_BYTES) return false;
        try (FileInputStream fis = new FileInputStream(file)) {
            byte[] magic = new byte[4];
            if (fis.read(magic) < 4) return false;
            return magic[0] == 'G' && magic[1] == 'G' && magic[2] == 'U' && magic[3] == 'F';
        } catch (Exception e) {
            return false;
        }
    }

    private double detectTotalRamGb() {
        try {
            var osBean = ManagementFactory.getOperatingSystemMXBean();
            if (osBean instanceof com.sun.management.OperatingSystemMXBean sunBean) {
                return sunBean.getTotalMemorySize() / (1024.0 * 1024.0 * 1024.0);
            }
        } catch (Throwable ignored) {
        }
        return 16.0;
    }
}
