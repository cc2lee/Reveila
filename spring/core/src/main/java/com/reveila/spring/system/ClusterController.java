package com.reveila.spring.system;

import com.reveila.cluster.ClusterService;
import com.reveila.system.Constants;
import com.reveila.system.InstalledPluginRecord;
import com.reveila.system.PluginProvisioner;
import com.reveila.system.Reveila;
import com.reveila.system.RolePrincipal;
import com.reveila.system.Subject;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Observability and administrative endpoints for the native Reveila Runtime Cluster.
 */
@RestController
@RequestMapping("/api/cluster")
public class ClusterController {

    private final Reveila reveila;

    public ClusterController(Reveila reveila) {
        this.reveila = reveila;
    }

    @GetMapping("/status")
    public ResponseEntity<Map<String, Object>> getStatus() {
        ClusterService clusterService = reveila.getClusterService();
        if (clusterService == null) {
            return ResponseEntity.ok(Map.of(
                    "available", false,
                    "message", "ClusterService is not registered in this runtime."
            ));
        }
        return ResponseEntity.ok(clusterService.getClusterStatus());
    }

    @PostMapping("/verify")
    public ResponseEntity<Map<String, Object>> verifyLeadership() {
        ClusterService clusterService = reveila.getClusterService();
        if (clusterService == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "ClusterService is not registered."));
        }
        boolean stillLeader = clusterService.verifyLeadership();
        return ResponseEntity.ok(Map.of(
                "stillLeader", stillLeader,
                "role", clusterService.getRole().name(),
                "term", clusterService.getCurrentTerm(),
                "leaderId", clusterService.getLeaderId() != null ? clusterService.getLeaderId() : ""
        ));
    }

    /**
     * Bidirectional standing-instruction delta sync endpoint for paired Desktop/Mobile Edge nodes.
     */
    @SuppressWarnings("unchecked")
    @PostMapping("/instructions/sync")
    public ResponseEntity<Map<String, Object>> syncInstructions(
            @RequestBody(required = false) Map<String, Object> payload,
            HttpServletRequest request
    ) {
        try {
            Map<String, Object> body = payload != null ? payload : Collections.emptyMap();
            Subject clusterSubject = new Subject();
            clusterSubject.getPrincipals().add(new RolePrincipal("system"));
            String remoteIp = request != null && request.getRemoteAddr() != null ? request.getRemoteAddr() : "127.0.0.1";
            Object result = reveila.invoke(
                    "AgentInstructionStore",
                    "handleSyncRequest",
                    new Object[]{body},
                    remoteIp,
                    clusterSubject
            );
            if (result instanceof Map<?, ?> map) {
                return ResponseEntity.ok((Map<String, Object>) map);
            }
            return ResponseEntity.ok(Map.of("ok", true, "result", result != null ? result : ""));
        } catch (Exception e) {
            return ResponseEntity.internalServerError().body(Map.of(
                    "ok", false,
                    "error", e.getMessage() != null ? e.getMessage() : "Instruction sync failed"
            ));
        }
    }

    /**
     * Cluster Lead plugin pool catalog mirror for Worker/Citizen nodes.
     */
    @GetMapping("/plugins/catalog")
    public ResponseEntity<?> getPluginCatalog(HttpServletRequest request) {
        if (!isClusterTokenValid(request)) {
            return ResponseEntity.status(403).body(Map.of("error", "Forbidden: invalid cluster token"));
        }
        try {
            File sysHome = resolveSystemHomeDir();
            File stagedCatalog = new File(resolvePluginRepoDir(sysHome), "catalog.json");
            if (stagedCatalog.exists() && stagedCatalog.isFile()) {
                String json = Files.readString(stagedCatalog.toPath(), StandardCharsets.UTF_8);
                return ResponseEntity.ok()
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(json);
            }
            List<Map<String, Object>> plugins = reveila.listInstalledPlugins().stream()
                    .map(ClusterController::installedRecordToCatalogEntry)
                    .toList();
            return ResponseEntity.ok(Map.of("plugins", plugins));
        } catch (Exception e) {
            return ResponseEntity.internalServerError().body(Map.of(
                    "error", e.getMessage() != null ? e.getMessage() : "Plugin catalog error"
            ));
        }
    }

    /**
     * Cluster Lead plugin artifact download endpoint for Worker/Citizen nodes (JARs and JSON manifests).
     */
    @GetMapping("/plugins/files/{pluginId}/{fileName:.+}")
    public ResponseEntity<?> downloadPluginArtifact(
            @PathVariable String pluginId,
            @PathVariable String fileName,
            HttpServletRequest request
    ) {
        if (!isClusterTokenValid(request)) {
            return ResponseEntity.status(403).body(Map.of("error", "Forbidden: invalid cluster token"));
        }
        if (isUnsafePathSegment(pluginId) || isUnsafePathSegment(fileName)) {
            return ResponseEntity.badRequest().body(Map.of("error", "Invalid plugin artifact path"));
        }

        File sysHome = resolveSystemHomeDir();
        File repoDir = resolvePluginRepoDir(sysHome);
        File localPluginsDir = reveila.getSystemContext() != null && reveila.getSystemContext().getProperties() != null
                ? PluginProvisioner.resolvePluginsDir(reveila.getSystemContext().getProperties())
                : new File(sysHome, Constants.PLUGIN_DIR_NAME);

        List<File> candidates = List.of(
                new File(new File(repoDir, pluginId), fileName),
                new File(new File(localPluginsDir, pluginId), fileName),
                new File(new File(sysHome, Constants.CONFIGS_DIR_NAME + "/" + Constants.PLUGIN_DIR_NAME), fileName)
        );
        File target = candidates.stream().filter(f -> f.exists() && f.isFile()).findFirst().orElse(null);
        if (target == null) {
            return ResponseEntity.status(404).body(Map.of("error", "Plugin artifact not found"));
        }

        MediaType mediaType = fileName.toLowerCase().endsWith(".json")
                ? MediaType.APPLICATION_JSON
                : MediaType.APPLICATION_OCTET_STREAM;
        Resource resource = new FileSystemResource(target);
        return ResponseEntity.ok()
                .contentType(mediaType)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + target.getName() + "\"")
                .body(resource);
    }

    private boolean isClusterTokenValid(HttpServletRequest request) {
        if (reveila.getSystemContext() == null || reveila.getSystemContext().getProperties() == null) {
            return true;
        }
        String secret = reveila.getSystemContext().getProperties().getProperty(Constants.CLUSTER_SECRET);
        if (secret == null || secret.isBlank()) {
            return true;
        }
        String provided = request != null ? request.getHeader(Constants.CLUSTER_TOKEN_HEADER) : null;
        return secret.trim().equals(provided != null ? provided.trim() : "");
    }

    private File resolveSystemHomeDir() {
        String home = reveila.getSystemContext() != null && reveila.getSystemContext().getProperties() != null
                ? reveila.getSystemContext().getProperties().getProperty(Constants.SYSTEM_HOME)
                : null;
        return new File(home != null && !home.isBlank() ? home : ".");
    }

    private File resolvePluginRepoDir(File sysHome) {
        String configured = reveila.getSystemContext() != null && reveila.getSystemContext().getProperties() != null
                ? reveila.getSystemContext().getProperties().getProperty(Constants.PLUGIN_REPOSITORY_PATH)
                : null;
        if (configured != null && !configured.isBlank()) {
            String expanded = configured
                    .replace("${" + Constants.SYSTEM_HOME + "}", sysHome.getAbsolutePath())
                    .replace("${system.home}", sysHome.getAbsolutePath());
            return new File(expanded);
        }
        return new File(sysHome, "downloads/plugins");
    }

    private static boolean isUnsafePathSegment(String segment) {
        return segment == null
                || segment.isBlank()
                || segment.equals(".")
                || segment.equals("..")
                || segment.contains("..")
                || segment.contains("/")
                || segment.contains("\\");
    }

    private static Map<String, Object> installedRecordToCatalogEntry(InstalledPluginRecord rec) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("pluginId", rec.getPluginId());
        map.put("displayName", rec.getPluginId());
        map.put("version", rec.getVersion());
        map.put("sha256", rec.getSha256());
        map.put("jarName", rec.getJarName());
        return map;
    }
}
