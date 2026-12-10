package com.reveila.server.api;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.reveila.cluster.ClusterService;
import com.reveila.safety.SecretManager;
import com.reveila.server.db.JdbcDataStore;
import com.reveila.server.model.ServerLocalModelManager;
import com.reveila.server.runtime.OversightTokenAuthority;
import com.reveila.system.Constants;
import com.reveila.system.InstalledPluginRecord;
import com.reveila.system.PluginCatalogEntry;
import com.reveila.system.PluginInstallResult;
import com.reveila.system.PluginProvisioner;
import com.reveila.system.Reveila;
import com.reveila.system.ReveilaEngine;
import com.reveila.system.RolePrincipal;
import com.reveila.system.Subject;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Framework-agnostic server API handlers shared by both the default Ktor server
 * ({@code :server:ktor}) and the optional Enterprise Spring Boot shell ({@code :spring:core}).
 */
public class ServerApiHandlers {

    private final Reveila reveila;
    private final JdbcDataStore dataStore;
    private final ServerLocalModelManager localModelManager;
    private final OversightTokenAuthority oversightAuthority;
    private final ObjectMapper mapper = new ObjectMapper();

    public ServerApiHandlers(
            Reveila reveila,
            JdbcDataStore dataStore,
            ServerLocalModelManager localModelManager,
            OversightTokenAuthority oversightAuthority
    ) {
        this.reveila = reveila;
        this.dataStore = dataStore;
        this.localModelManager = localModelManager;
        this.oversightAuthority = oversightAuthority;
    }

    // =========================================================================
    // 1. Unified Component Invocation (/api/components/{componentName}/invoke)
    // =========================================================================

    public ApiResult invokeComponent(
            String componentName,
            InvocationPayload request,
            String callerIp,
            Collection<String> authenticatedRoles,
            String authorizationHeader,
            String oversightTokenHeader
    ) throws Exception {
        if (request == null || request.getMethodName() == null || request.getMethodName().isBlank()) {
            return ApiResult.badRequest("Invalid invocation request: 'methodName' is required.");
        }

        // Enforce Dual-Key Oversight if token header is present
        boolean hasValidOversight = false;
        if (oversightTokenHeader != null && !oversightTokenHeader.isBlank()) {
            if (oversightAuthority == null || !oversightAuthority.isValidToken(oversightTokenHeader)) {
                return ApiResult.forbidden("Dual-Key Requirement Failed: Missing or invalid Oversight Token.");
            }
            hasValidOversight = true;
        }

        // Enforce API version compatibility
        String clientVersion = request.getVersion();
        String backendVersion = resolveBackendVersion();
        if (!isVersionCompatible(clientVersion, backendVersion)) {
            String resolvedClientVersion = clientVersion != null ? clientVersion : "missing";
            return ApiResult.status(409, Map.of(
                    "error", "API Version Conflict",
                    "message", String.format(
                            "Client version '%s' is incompatible with deployed backend version '%s'.",
                            resolvedClientVersion, backendVersion),
                    "clientVersion", resolvedClientVersion,
                    "backendVersion", backendVersion
            ));
        }

        Object[] args = request.getArgs();
        Subject subject = buildSubject(authenticatedRoles, authorizationHeader, args, hasValidOversight);
        Object result = reveila.invoke(componentName, request.getMethodName(), args, callerIp, subject);
        return ApiResult.ok(result);
    }

    public boolean isValidJitToken(String token) {
        if (token == null || token.isBlank()) {
            return false;
        }
        try {
            if (reveila != null && reveila.getSystemContext() != null) {
                var proxy = reveila.getSystemContext().getProxy("SecretManager");
                if (proxy != null && proxy.getInstance() instanceof SecretManager sm) {
                    return sm.validateToken(token);
                }
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    public boolean isValidClusterToken(String providedToken) {
        if (reveila == null || reveila.getSystemContext() == null || reveila.getSystemContext().getProperties() == null) {
            return false;
        }
        String expected = reveila.getSystemContext().getProperties().getProperty(Constants.CLUSTER_SECRET);
        return expected != null && !expected.isBlank() && expected.trim().equals(providedToken != null ? providedToken.trim() : "");
    }

    private Subject buildSubject(
            Collection<String> roles,
            String authHeader,
            Object[] args,
            boolean hasValidOversight
    ) {
        Subject subject = new Subject();
        if (roles != null) {
            for (String role : roles) {
                if (role != null && !role.isBlank()) {
                    String normalized = role.startsWith("ROLE_") ? role.substring(5) : role;
                    subject.getPrincipals().add(new RolePrincipal(normalized.toLowerCase()));
                }
            }
        }
        String jitToken = extractJitToken(authHeader, args);
        if (jitToken != null && isValidJitToken(jitToken)) {
            subject.getPrincipals().add(new RolePrincipal(Constants.SYSTEM));
            subject.getPrincipals().add(new RolePrincipal(Constants.PLUGIN));
        }
        if (hasValidOversight) {
            subject.getPrincipals().add(new RolePrincipal("overwatch-operator"));
        }
        return subject;
    }

    private String extractJitToken(String authHeader, Object[] args) {
        if (authHeader != null && authHeader.regionMatches(true, 0, "Bearer ", 0, 7)) {
            String token = authHeader.substring(7).trim();
            if (!token.isEmpty()) {
                return token;
            }
        }
        if (args != null && args.length > 0 && args[0] instanceof String s
                && (s.startsWith("jit_") || s.startsWith("JIT-"))) {
            return s;
        }
        return null;
    }

    public String resolveBackendVersion() {
        try {
            String version = reveila.getVersion();
            if (version != null && !version.isBlank()) {
                return version.trim();
            }
            if (reveila.getSystemContext() != null && reveila.getSystemContext().getProperties() != null) {
                String propVer = reveila.getSystemContext().getProperties()
                        .getProperty(Constants.SYSTEM_VERSION, Constants.DEFAULT_SYSTEM_VERSION);
                if (propVer != null && !propVer.isBlank()) {
                    return propVer.trim();
                }
            }
        } catch (Exception ignored) {
        }
        return Constants.DEFAULT_SYSTEM_VERSION;
    }

    private boolean isVersionCompatible(String clientVersion, String backendVersion) {
        if (clientVersion == null || clientVersion.isBlank()) {
            return false;
        }
        return ReveilaEngine.normalizeVersion(backendVersion)
                .equals(ReveilaEngine.normalizeVersion(clientVersion));
    }

    // =========================================================================
    // 2. Health & Info (/health, /info)
    // =========================================================================

    public ApiResult health() {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("status", "UP");
        details.put("database", dataStore != null && dataStore.isAvailable() ? "UP" : "FALLBACK_JSON");
        ClusterService cs = reveila != null ? reveila.getClusterService() : null;
        if (cs != null) {
            details.put("clusterRole", cs.getRole().name());
            details.put("nodeId", cs.getNodeId());
        }
        return ApiResult.ok(details);
    }

    public ApiResult info(String hostRuntime) {
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("name", "Reveila");
        info.put("version", resolveBackendVersion());
        info.put("host", hostRuntime);
        return ApiResult.ok(info);
    }

    // =========================================================================
    // 3. Cluster (/api/cluster/**)
    // =========================================================================

    public ApiResult getClusterStatus() {
        ClusterService cs = reveila.getClusterService();
        if (cs == null) {
            return ApiResult.ok(Map.of(
                    "available", false,
                    "message", "ClusterService is not registered in this runtime."
            ));
        }
        return ApiResult.ok(cs.getClusterStatus());
    }

    public ApiResult verifyLeadership() {
        ClusterService cs = reveila.getClusterService();
        if (cs == null) {
            return ApiResult.badRequest("ClusterService is not registered.");
        }
        boolean stillLeader = cs.verifyLeadership();
        return ApiResult.ok(Map.of(
                "stillLeader", stillLeader,
                "role", cs.getRole().name(),
                "term", cs.getCurrentTerm(),
                "leaderId", cs.getLeaderId() != null ? cs.getLeaderId() : ""
        ));
    }

    public ApiResult syncInstructions(Map<String, Object> payload, String remoteIp) {
        try {
            Map<String, Object> body = payload != null ? payload : Collections.emptyMap();
            Subject subject = new Subject();
            subject.getPrincipals().add(new RolePrincipal("system"));
            Object result = reveila.invoke(
                    "AgentInstructionStore",
                    "handleSyncRequest",
                    new Object[]{body},
                    remoteIp != null ? remoteIp : "127.0.0.1",
                    subject
            );
            if (result instanceof Map<?, ?> map) {
                return ApiResult.ok(map);
            }
            return ApiResult.ok(Map.of("ok", true, "result", result != null ? result : ""));
        } catch (Exception e) {
            return ApiResult.status(500, Map.of(
                    "ok", false,
                    "error", e.getMessage() != null ? e.getMessage() : "Instruction sync failed"
            ));
        }
    }

    public ApiResult getPluginCatalog(String clusterTokenHeader) {
        if (!isClusterTokenPermitted(clusterTokenHeader)) {
            return ApiResult.forbidden("Forbidden: invalid cluster token");
        }
        try {
            File sysHome = resolveSystemHomeFile();
            File stagedCatalog = new File(resolvePluginRepoDir(sysHome), "catalog.json");
            if (stagedCatalog.exists() && stagedCatalog.isFile()) {
                return ApiResult.okRawJson(Files.readString(stagedCatalog.toPath(), StandardCharsets.UTF_8));
            }
            List<Map<String, Object>> plugins = reveila.listInstalledPlugins().stream()
                    .map(ServerApiHandlers::installedRecordToCatalogEntry)
                    .toList();
            return ApiResult.ok(Map.of("plugins", plugins));
        } catch (Exception e) {
            return ApiResult.status(500, Map.of("error", e.getMessage() != null ? e.getMessage() : "Plugin catalog error"));
        }
    }

    public ApiResult downloadPluginArtifact(String pluginId, String fileName, String clusterTokenHeader) {
        if (!isClusterTokenPermitted(clusterTokenHeader)) {
            return ApiResult.forbidden("Forbidden: invalid cluster token");
        }
        if (isUnsafePathSegment(pluginId) || isUnsafePathSegment(fileName)) {
            return ApiResult.badRequest("Invalid plugin artifact path");
        }
        File sysHome = resolveSystemHomeFile();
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
            return ApiResult.notFound("Plugin artifact not found");
        }
        String contentType = fileName.toLowerCase().endsWith(".json")
                ? "application/json"
                : "application/octet-stream";
        return ApiResult.file(target, contentType);
    }

    private boolean isClusterTokenPermitted(String provided) {
        if (reveila.getSystemContext() == null || reveila.getSystemContext().getProperties() == null) {
            return true;
        }
        String secret = reveila.getSystemContext().getProperties().getProperty(Constants.CLUSTER_SECRET);
        if (secret == null || secret.isBlank()) {
            return true;
        }
        return secret.trim().equals(provided != null ? provided.trim() : "");
    }

    // =========================================================================
    // 4. Inbound Channel Webhooks (/api/channels/{channel}/webhook)
    // =========================================================================

    public ApiResult verifyChannelWebhook(String channel, String verifyToken, String challenge, String remoteIp) {
        try {
            Subject subject = new Subject();
            subject.getPrincipals().add(new RolePrincipal("ui-client"));
            Object res = reveila.invoke(
                    "InboundChannelGateway",
                    "verifyWebhookChallenge",
                    new Object[]{channel, verifyToken, challenge},
                    remoteIp != null ? remoteIp : "127.0.0.1",
                    subject
            );
            if (res instanceof Map<?, ?> map) {
                if (!Boolean.TRUE.equals(map.get("ok"))) {
                    Object err = map.get("error");
                    return ApiResult.status(403, err != null ? String.valueOf(err) : "Forbidden");
                }
                Object ch = map.get("challenge");
                return ApiResult.okText(ch != null ? String.valueOf(ch) : "");
            }
            return ApiResult.okText(challenge != null ? challenge : "");
        } catch (Exception e) {
            return ApiResult.status(500, e.getMessage() != null ? e.getMessage() : "Verification failed");
        }
    }

    public ApiResult receiveChannelWebhook(String channel, boolean autoReply, Map<String, Object> payload, String remoteIp) {
        try {
            Map<String, Object> body = payload != null ? payload : Collections.emptyMap();
            Subject subject = new Subject();
            subject.getPrincipals().add(new RolePrincipal("ui-client"));
            Object result = reveila.invoke(
                    "InboundChannelGateway",
                    "handleInboundWebhook",
                    new Object[]{channel, body, autoReply},
                    remoteIp != null ? remoteIp : "127.0.0.1",
                    subject
            );
            if (result instanceof Map<?, ?> map) {
                return ApiResult.ok(map);
            }
            return ApiResult.ok(Map.of("ok", true, "answer", result != null ? result.toString() : ""));
        } catch (Exception e) {
            return ApiResult.status(500, Map.of(
                    "ok", false,
                    "error", e.getMessage() != null ? e.getMessage() : "Inbound channel processing failed"
            ));
        }
    }

    // =========================================================================
    // 5. Tasks (/api/tasks/**)
    // =========================================================================

    public ApiResult listTasks() {
        File dir = new File(resolveSystemHomePath().toFile(), "tasks");
        if (!dir.exists() || !dir.isDirectory()) {
            return ApiResult.ok(Collections.emptyList());
        }
        File[] files = dir.listFiles((d, name) -> name.toLowerCase().endsWith(".json"));
        if (files == null) {
            return ApiResult.ok(Collections.emptyList());
        }
        List<Map<String, Object>> tasks = Arrays.stream(files).map(file -> {
            Map<String, Object> map = new HashMap<>();
            map.put("filename", file.getName());
            try {
                map.put("content", Files.readString(file.toPath()));
            } catch (Exception e) {
                map.put("error", "Error reading file: " + e.getMessage());
            }
            return map;
        }).collect(Collectors.toList());
        return ApiResult.ok(tasks);
    }

    public ApiResult saveTask(String filename, String content) {
        try {
            if (filename == null || filename.isBlank() || isUnsafePathSegment(filename)) {
                return ApiResult.badRequest("Valid filename is required.");
            }
            String resolved = filename.toLowerCase().endsWith(".json") ? filename : filename + ".json";
            File dir = new File(resolveSystemHomePath().toFile(), "tasks");
            if (!dir.exists()) {
                dir.mkdirs();
            }
            Files.writeString(new File(dir, resolved).toPath(), content != null ? content : "");
            return ApiResult.okText("Task saved successfully: " + resolved);
        } catch (Exception e) {
            return ApiResult.status(500, "Failed to save task: " + e.getMessage());
        }
    }

    public ApiResult deleteTask(String filename) {
        try {
            if (filename == null || isUnsafePathSegment(filename)) {
                return ApiResult.badRequest("Invalid filename.");
            }
            File file = new File(new File(resolveSystemHomePath().toFile(), "tasks"), filename);
            if (file.exists() && file.isFile()) {
                return file.delete()
                        ? ApiResult.okText("Task deleted successfully.")
                        : ApiResult.status(500, "Failed to delete file.");
            }
            return ApiResult.notFound("Task not found.");
        } catch (Exception e) {
            return ApiResult.status(500, "Failed to delete task: " + e.getMessage());
        }
    }

    // =========================================================================
    // 6. UI Config (/api/config/ui)
    // =========================================================================

    public ApiResult getUiConfig(String tableId) {
        try {
            String resolvedId = (tableId == null || tableId.isBlank()) ? "ui-config" : tableId;
            if (isUnsafePathSegment(resolvedId)) {
                return ApiResult.badRequest("Invalid tableId.");
            }
            File sysHome = resolveSystemHomeFile();
            File configFile = new File(sysHome, "configs/ui/" + resolvedId + ".json");
            if (!configFile.exists()) {
                configFile = new File(sysHome, "configs/" + resolvedId + ".json");
            }
            if (!configFile.exists()) {
                return ApiResult.ok(mapper.readTree("{\"table\": {\"displayColumns\": [\"riskScore\", \"timestamp\"]}}"));
            }
            return ApiResult.ok(mapper.readTree(configFile));
        } catch (IOException e) {
            return ApiResult.status(500, Map.of("error", "Failed to read UI config: " + e.getMessage()));
        }
    }

    // =========================================================================
    // 7. Settings & Plugins (/api/settings/**)
    // =========================================================================

    public ApiResult listSettingsTabs() throws IOException {
        Path dir = resolveSystemHomePath().resolve("configs/settings");
        if (!Files.exists(dir)) {
            return ApiResult.ok(Collections.emptyList());
        }
        try (var stream = Files.list(dir)) {
            List<String> tabs = stream
                    .filter(p -> p.toString().endsWith(".properties") || p.toString().endsWith(".json"))
                    .map(p -> p.getFileName().toString().replaceAll("\\.(properties|json)$", ""))
                    .distinct()
                    .collect(Collectors.toList());
            return ApiResult.ok(tabs);
        }
    }

    public ApiResult getSettingsTab(String tab) throws IOException {
        if (isUnsafePathSegment(tab)) {
            return ApiResult.badRequest("Invalid tab name.");
        }
        Path dir = resolveSystemHomePath().resolve("configs/settings");
        Path propFile = dir.resolve(tab + ".properties");
        Path jsonFile = dir.resolve(tab + ".json");
        if (!Files.exists(propFile) && !Files.exists(jsonFile)) {
            return ApiResult.notFound("Settings tab not found: " + tab);
        }
        Map<String, Map<String, Object>> map = new LinkedHashMap<>();
        if (Files.exists(propFile)) {
            Properties props = new Properties();
            try (InputStream is = Files.newInputStream(propFile)) {
                props.load(is);
            }
            props.forEach((k, v) -> map.put(k.toString(), Map.of(
                    "value", v.toString(),
                    "editable", true,
                    "type", "string"
            )));
        }
        if (Files.exists(jsonFile)) {
            Map<String, Map<String, Object>> jsonSettings = mapper.readValue(
                    jsonFile.toFile(), new TypeReference<>() {});
            map.putAll(jsonSettings);
        }
        return ApiResult.ok(map);
    }

    public ApiResult saveSettingsTab(String tab, Map<String, Object> updates) throws Exception {
        if (isUnsafePathSegment(tab)) {
            return ApiResult.badRequest("Invalid tab name.");
        }
        Path sysHome = resolveSystemHomePath();
        Path dir = sysHome.resolve("configs/settings");
        Path propFile = dir.resolve(tab + ".properties");
        Path jsonFile = dir.resolve(tab + ".json");
        Path mainFile = sysHome.resolve("configs/reveila.properties");

        Map<String, String> flattenedUpdates = new LinkedHashMap<>();
        if (Files.exists(jsonFile)) {
            Map<String, Map<String, Object>> existing = mapper.readValue(jsonFile.toFile(), new TypeReference<>() {});
            for (Map.Entry<String, Object> entry : updates.entrySet()) {
                Map<String, Object> def = existing.computeIfAbsent(entry.getKey(), k -> new LinkedHashMap<>(Map.of(
                        "editable", true,
                        "type", "string"
                )));
                if (Boolean.FALSE.equals(def.get("editable"))) {
                    continue;
                }
                def.put("value", entry.getValue());
                String propKey = def.get("propertyKey") != null && !String.valueOf(def.get("propertyKey")).isBlank()
                        ? String.valueOf(def.get("propertyKey"))
                        : entry.getKey();
                if (entry.getValue() instanceof List<?> list) {
                    flattenedUpdates.put(propKey, list.stream().map(String::valueOf).collect(Collectors.joining(",")));
                } else {
                    flattenedUpdates.put(propKey, String.valueOf(entry.getValue()));
                }
            }
            mapper.writerWithDefaultPrettyPrinter().writeValue(jsonFile.toFile(), existing);
        } else {
            Properties tabProps = new Properties();
            if (Files.exists(propFile)) {
                try (InputStream is = Files.newInputStream(propFile)) {
                    tabProps.load(is);
                }
            }
            updates.forEach((k, v) -> {
                String valStr = String.valueOf(v);
                tabProps.put(k, valStr);
                flattenedUpdates.put(k, valStr);
            });
            Files.createDirectories(dir);
            try (OutputStream os = Files.newOutputStream(propFile)) {
                tabProps.store(os, "Updated via Dashboard Settings");
            }
        }

        Properties mainProps = new Properties();
        if (Files.exists(mainFile)) {
            try (InputStream is = Files.newInputStream(mainFile)) {
                mainProps.load(is);
            }
        }
        mainProps.putAll(flattenedUpdates);
        Files.createDirectories(mainFile.getParent());
        try (OutputStream os = Files.newOutputStream(mainFile)) {
            mainProps.store(os, "Merged from Settings tab: " + tab);
        }

        if (dataStore != null) {
            flattenedUpdates.forEach(dataStore::upsertGlobalSetting);
        }

        ClusterService cs = reveila.getClusterService();
        if (cs != null) {
            cs.publishConfigUpdate(new HashMap<>(flattenedUpdates));
        }

        if (reveila.getSystemContext() != null && reveila.getSystemContext().getPlatformAdapter() != null) {
            reveila.getSystemContext().getPlatformAdapter().loadProperties(null);
        }
        return ApiResult.ok(Map.of("ok", true));
    }

    public ApiResult listRegisteredPlugins() {
        return ApiResult.ok(dataStore != null ? dataStore.listPlugins() : Collections.emptyList());
    }

    @SuppressWarnings("unchecked")
    public ApiResult registerPlugin(Map<String, Object> body) throws IOException {
        Map<String, Object> metadata = body != null && body.get("metadata") instanceof Map<?, ?> m
                ? new LinkedHashMap<>((Map<String, Object>) m)
                : new LinkedHashMap<>();
        String pluginId = metadata.get("pluginId") != null ? String.valueOf(metadata.get("pluginId")) : "";
        if (pluginId.isBlank() || isUnsafePathSegment(pluginId)) {
            return ApiResult.badRequest("Valid pluginId is required.");
        }
        String version = metadata.get("version") != null ? String.valueOf(metadata.get("version")) : "1.0.0";
        String status = metadata.get("status") != null ? String.valueOf(metadata.get("status")) : "ACTIVE";
        String targetRole = metadata.get("targetClusterRole") != null ? String.valueOf(metadata.get("targetClusterRole")) : null;
        metadata.put("status", status);

        Path sysHome = resolveSystemHomePath();
        Object manifestObj = body != null ? body.get("manifest") : null;
        if (manifestObj instanceof Map<?, ?>) {
            Path perimeterPath = sysHome.resolve("configs/global-perimeter.json");
            JsonNode perimeterNode = Files.exists(perimeterPath) ? mapper.readTree(perimeterPath.toFile()) : null;
            ObjectNode root = mapper.valueToTree(manifestObj);
            if (perimeterNode != null) {
                if (root.has("plugin") && root.get("plugin").isObject()) {
                    ((ObjectNode) root.get("plugin")).set("agency_perimeter", perimeterNode);
                } else {
                    root.set("agency_perimeter", perimeterNode);
                }
            }
            Path configsPluginsDir = sysHome.resolve("configs/plugins");
            Files.createDirectories(configsPluginsDir);
            mapper.writerWithDefaultPrettyPrinter()
                    .writeValue(configsPluginsDir.resolve(pluginId + ".json").toFile(), root);
        }

        if (dataStore != null) {
            dataStore.upsertPlugin(pluginId, version, status, targetRole);
        }

        if (targetRole != null && !targetRole.isBlank() && reveila.getClusterService() != null) {
            reveila.getClusterService().assignPlugins("ROLE:" + targetRole.trim(), List.of(pluginId), true);
        }
        return ApiResult.ok(metadata);
    }

    public ApiResult listPluginPool(boolean refresh) {
        List<Map<String, Object>> entries = reveila.listPoolPlugins(refresh).stream()
                .map(PluginCatalogEntry::toMap)
                .toList();
        return ApiResult.ok(entries);
    }

    public ApiResult listInstalledPlugins() {
        List<Map<String, Object>> records = reveila.listInstalledPlugins().stream()
                .map(InstalledPluginRecord::toMap)
                .toList();
        return ApiResult.ok(records);
    }

    public ApiResult installPluginFromPool(Map<String, Object> body) {
        Object rawId = body != null ? body.get("pluginId") : null;
        String pluginId = rawId != null ? String.valueOf(rawId).trim() : "";
        if (pluginId.isEmpty()) {
            return ApiResult.badRequest("pluginId is required");
        }
        boolean force = body.get("force") instanceof Boolean b && b;
        try {
            PluginInstallResult res = reveila.installAndStartPlugin(pluginId, force);
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("ok", true);
            payload.put("pluginId", res.getPluginId());
            payload.put("version", res.getVersion());
            payload.put("sha256", res.getSha256());
            payload.put("downloaded", res.getDownloaded());
            payload.put("perimeterEnforced", res.getPerimeterEnforced());
            payload.put("message", res.getMessage());
            return ApiResult.ok(payload);
        } catch (Exception e) {
            return ApiResult.status(400, Map.of(
                    "ok", false,
                    "error", e.getMessage() != null ? e.getMessage() : "Plugin installation failed"
            ));
        }
    }

    public ApiResult assignPluginsToCluster(Map<String, Object> body) {
        ClusterService cs = reveila.getClusterService();
        if (cs == null) {
            return ApiResult.status(400, Map.of("ok", false, "error", "ClusterService is not active."));
        }
        String target = body != null && body.get("target") != null ? String.valueOf(body.get("target")) : "ALL";
        List<String> pluginIds = new ArrayList<>();
        if (body != null && body.get("pluginIds") instanceof List<?> rawList) {
            for (Object item : rawList) {
                if (item != null && !String.valueOf(item).isBlank()) {
                    pluginIds.add(String.valueOf(item).trim());
                }
            }
        }
        return ApiResult.ok(cs.assignPlugins(target, pluginIds, true));
    }

    public ApiResult deletePlugin(String pluginId) {
        if (pluginId != null && !pluginId.isBlank()) {
            reveila.uninstallAndStopPlugin(pluginId);
            if (dataStore != null) {
                dataStore.deletePlugin(pluginId);
            }
        }
        return ApiResult.ok(Map.of("ok", true));
    }

    public ApiResult getUiText(String lang) throws IOException {
        String safeLang = (lang == null || lang.isBlank() || isUnsafePathSegment(lang)) ? "en" : lang;
        Path sysHome = resolveSystemHomePath();
        Path file = sysHome.resolve("resources/ui/" + safeLang + "/text." + safeLang + ".properties");
        if (!Files.exists(file)) {
            file = sysHome.resolve("resources/ui/en/text.en.properties");
        }
        if (!Files.exists(file)) {
            return ApiResult.notFound("UI text bundle not found.");
        }
        Properties props = new Properties();
        try (InputStream is = Files.newInputStream(file)) {
            props.load(is);
        }
        Map<String, String> map = new LinkedHashMap<>();
        props.forEach((k, v) -> map.put(k.toString(), v.toString()));
        return ApiResult.ok(map);
    }

    // =========================================================================
    // 8. Governance Audit (/api/governance/audit)
    // =========================================================================

    public ApiResult recordGovernanceAudit(Map<String, Object> record) {
        Map<String, Object> mutable = record != null ? new LinkedHashMap<>(record) : new LinkedHashMap<>();
        mutable.putIfAbsent("sessionId", UUID.randomUUID().toString());
        enforceSovereigntyPolicy(mutable);
        Map<String, Object> saved = dataStore != null ? dataStore.saveAuditLog(mutable) : mutable;
        return ApiResult.ok(saved);
    }

    private void enforceSovereigntyPolicy(Map<String, Object> record) {
        try {
            File policyFile = new File(resolveSystemHomeFile(), "configs/governance-policy.json");
            if (!policyFile.exists()) {
                record.putIfAbsent("status", "APPROVED");
                record.putIfAbsent("riskScore", BigDecimal.valueOf(0.10));
                return;
            }
            JsonNode policy = mapper.readTree(policyFile);
            String action = record.get("proposedAction") != null ? String.valueOf(record.get("proposedAction")) : null;
            if (action == null) {
                record.putIfAbsent("status", "APPROVED");
                record.putIfAbsent("riskScore", BigDecimal.valueOf(0.10));
                return;
            }
            List<String> restricted = new ArrayList<>();
            if (policy.has("restrictedKeywords")) {
                policy.get("restrictedKeywords").forEach(n -> restricted.add(n.asText()));
            }
            long matches = restricted.stream()
                    .filter(k -> action.toUpperCase().contains(k.toUpperCase()))
                    .count();
            if (matches > 0) {
                record.put("status", "INTERCEPTED");
                if (policy.has("policyName")) {
                    record.put("policyTriggered", policy.get("policyName").asText());
                }
                double base = policy.path("baseRiskScore").asDouble(0.5);
                double penalty = policy.path("keywordPenalty").asDouble(0.2);
                BigDecimal score = BigDecimal.valueOf(base + (matches * penalty)).min(BigDecimal.ONE);
                record.put("riskScore", score);
            } else {
                record.putIfAbsent("status", "APPROVED");
                record.putIfAbsent("riskScore", BigDecimal.valueOf(0.10));
            }
        } catch (Exception e) {
            record.put("status", "ERROR");
        }
    }

    // =========================================================================
    // 9. Local Models (/api/local-models/**)
    // =========================================================================

    public ServerLocalModelManager getLocalModelManager() {
        return localModelManager;
    }

    // =========================================================================
    // 10. Self-Improving Plugin Forge (/api/forge/**)
    // =========================================================================

    public ApiResult getForgeStatus() {
        return invokeForgeMethod("getStatus");
    }

    public ApiResult updateForgeSettings(Map<String, Object> body) {
        boolean enabled = body != null && Boolean.TRUE.equals(body.get("enabled"));
        String mode = body != null && body.get("mode") != null ? String.valueOf(body.get("mode")) : "USER_APPROVAL";
        boolean autoNeed = body != null && Boolean.TRUE.equals(body.get("autonomousNeedEnabled"));
        return invokeForgeMethod("updateSettings", enabled, mode, autoNeed);
    }

    public ApiResult listPendingForgedPlugins() {
        return invokeForgeMethod("listPendingApprovals");
    }

    public ApiResult listForgedPlugins() {
        return invokeForgeMethod("listForgedPlugins");
    }

    public ApiResult getForgedPluginDetail(String pluginId) {
        return invokeForgeMethod("getForgedPluginDetail", pluginId);
    }

    public ApiResult approveForgedPlugin(String pluginId) {
        return invokeForgeMethod("approvePlugin", pluginId);
    }

    public ApiResult rejectForgedPlugin(String pluginId, String reason) {
        return invokeForgeMethod("rejectPlugin", pluginId, reason != null ? reason : "Rejected by user");
    }

    public ApiResult uninstallForgedPlugin(String pluginId) {
        return invokeForgeMethod("uninstallForgedPlugin", pluginId);
    }

    private ApiResult invokeForgeMethod(String methodName, Object... args) {
        try {
            Subject subject = new Subject();
            subject.getPrincipals().add(new RolePrincipal("admin"));
            subject.getPrincipals().add(new RolePrincipal("user"));
            Object res = reveila.invoke("PluginForgeService", methodName, args, "127.0.0.1", subject);
            if (res == null) {
                return ApiResult.notFound("Not found");
            }
            return ApiResult.ok(res);
        } catch (Exception e) {
            return ApiResult.status(503, Map.of(
                    "ok", false,
                    "error", e.getMessage() != null ? e.getMessage() : "PluginForgeService unavailable"
            ));
        }
    }

    // =========================================================================
    // 11. Self-Healing Runtime (/api/heal/**)
    // =========================================================================

    public ApiResult getHealStatus() {
        return invokeHealMethod("getStatus");
    }

    public ApiResult updateHealSettings(Map<String, Object> body) {
        boolean enabled = body != null && Boolean.TRUE.equals(body.get("enabled"));
        String mode = body != null && body.get("mode") != null ? String.valueOf(body.get("mode")) : "USER_APPROVAL";
        return invokeHealMethod("updateSettings", enabled, mode);
    }

    public ApiResult listHealIncidents(String statusFilter) {
        return invokeHealMethod("listIncidents", statusFilter);
    }

    public ApiResult listPendingHeals() {
        return invokeHealMethod("listPendingHeals");
    }

    public ApiResult approveHeal(String incidentId) {
        return invokeHealMethod("approveHeal", incidentId);
    }

    public ApiResult rejectHeal(String incidentId, String reason) {
        return invokeHealMethod("rejectHeal", incidentId, reason != null ? reason : "Rejected by user");
    }

    private ApiResult invokeHealMethod(String methodName, Object... args) {
        try {
            Subject subject = new Subject();
            subject.getPrincipals().add(new RolePrincipal("admin"));
            subject.getPrincipals().add(new RolePrincipal("user"));
            Object res = reveila.invoke("SelfHealingService", methodName, args, "127.0.0.1", subject);
            if (res == null) {
                return ApiResult.notFound("Not found");
            }
            return ApiResult.ok(res);
        } catch (Exception e) {
            return ApiResult.status(503, Map.of(
                    "ok", false,
                    "error", e.getMessage() != null ? e.getMessage() : "SelfHealingService unavailable"
            ));
        }
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    public Path resolveSystemHomePath() {
        return resolveSystemHomeFile().toPath();
    }

    public File resolveSystemHomeFile() {
        try {
            if (reveila != null && reveila.getSystemContext() != null && reveila.getSystemContext().getProperties() != null) {
                String home = reveila.getSystemContext().getProperties().getProperty(Constants.SYSTEM_HOME);
                if (home != null && !home.isBlank()) {
                    return new File(home);
                }
            }
        } catch (Exception ignored) {
        }
        String sysProp = System.getProperty(Constants.SYSTEM_HOME);
        if (sysProp != null && !sysProp.isBlank()) {
            return new File(sysProp);
        }
        String env = System.getenv("REVEILA_HOME");
        if (env != null && !env.isBlank()) {
            return new File(env);
        }
        return new File("../../system-home/standard");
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
