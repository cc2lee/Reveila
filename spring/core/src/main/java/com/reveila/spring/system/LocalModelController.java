package com.reveila.spring.system;

import java.util.List;
import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.reveila.spring.service.ServerLocalModelManager;

/**
 * REST endpoints exposing server-side hardware capabilities, GGUF model catalog,
 * resumable model downloads (curated & custom URLs), and llama-server runtime management
 * to the Aegin Web UI.
 */
@RestController
@RequestMapping("/api/local-models")
public class LocalModelController {

    private final ServerLocalModelManager manager;

    public LocalModelController(ServerLocalModelManager manager) {
        this.manager = manager;
    }

    @GetMapping("/status")
    public ResponseEntity<Map<String, Object>> getEngineStatus() {
        return ResponseEntity.ok(manager.getEngineStatus());
    }

    @GetMapping("/capabilities")
    public ResponseEntity<Map<String, Object>> getCapabilities() {
        return ResponseEntity.ok(manager.getCapabilities());
    }

    @GetMapping("/catalog")
    public ResponseEntity<List<Map<String, Object>>> getCatalog() {
        return ResponseEntity.ok(manager.getCatalogForServer());
    }

    @GetMapping("/check")
    public ResponseEntity<Map<String, Object>> checkAvailability(@RequestParam(value = "model", required = false) String model) {
        return ResponseEntity.ok(manager.checkModelAvailability(model));
    }

    @GetMapping("/download-state")
    public ResponseEntity<Map<String, Object>> getDownloadState() {
        return ResponseEntity.ok(manager.getDownloadState());
    }

    @PostMapping("/download")
    public ResponseEntity<Map<String, Object>> downloadModel(@RequestBody Map<String, Object> body) {
        String modelName = body != null && body.get("modelName") != null ? String.valueOf(body.get("modelName")) : "";
        boolean deleteExisting = body != null && Boolean.TRUE.equals(body.get("deleteExistingModels"));
        boolean started = manager.startManifestDownload(modelName, deleteExisting);
        return ResponseEntity.ok(Map.of("started", started));
    }

    @PostMapping("/download-custom")
    public ResponseEntity<Map<String, Object>> downloadCustomModel(@RequestBody Map<String, Object> body) {
        String url = body != null && body.get("url") != null ? String.valueOf(body.get("url")) : "";
        String filename = body != null && body.get("filename") != null ? String.valueOf(body.get("filename")) : "";
        boolean deleteExisting = body != null && Boolean.TRUE.equals(body.get("deleteExistingModels"));
        boolean started = manager.startCustomDownload(url, filename, deleteExisting);
        return ResponseEntity.ok(Map.of("started", started));
    }

    @PostMapping("/pause")
    public ResponseEntity<Map<String, Object>> pauseDownload() {
        manager.pauseDownload();
        return ResponseEntity.ok(Map.of("ok", true));
    }

    @PostMapping("/cancel")
    public ResponseEntity<Map<String, Object>> cancelDownload(@RequestBody(required = false) Map<String, Object> body) {
        String modelName = body != null && body.get("modelName") != null ? String.valueOf(body.get("modelName")) : "";
        manager.cancelDownload(modelName);
        return ResponseEntity.ok(Map.of("ok", true));
    }

    @PostMapping("/install-runtime")
    public ResponseEntity<Map<String, Object>> installRuntime(@RequestBody(required = false) Map<String, Object> body) {
        boolean force = body != null && Boolean.TRUE.equals(body.get("forceReinstall"));
        return ResponseEntity.ok(manager.installLlamaRuntime(force));
    }

    @PostMapping("/ensure-ready")
    public ResponseEntity<Map<String, Object>> ensureReady(@RequestBody(required = false) Map<String, Object> body) {
        String model = body != null && body.get("modelName") != null ? String.valueOf(body.get("modelName")) : "";
        boolean ready = manager.ensureLlamaServerReady(model);
        return ResponseEntity.ok(Map.of("ready", ready));
    }

    @GetMapping("/detected-apps")
    public ResponseEntity<List<Map<String, Object>>> detectedApps() {
        return ResponseEntity.ok(manager.detectLocalLlmApps());
    }
}
