package com.reveila.spring.system;

import com.reveila.server.api.ServerApiHandlers;
import com.reveila.system.Constants;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Thin Spring MVC adapter for {@code /api/cluster/**}, delegating to {@link ServerApiHandlers}.
 */
@RestController
@RequestMapping("/api/cluster")
public class ClusterController {

    private final ServerApiHandlers handlers;

    public ClusterController(ServerApiHandlers handlers) {
        this.handlers = handlers;
    }

    @GetMapping("/status")
    public ResponseEntity<Object> getStatus() {
        return TaskController.toResponseEntity(handlers.getClusterStatus());
    }

    @PostMapping("/verify")
    public ResponseEntity<Object> verifyLeadership() {
        return TaskController.toResponseEntity(handlers.verifyLeadership());
    }

    @PostMapping("/instructions/sync")
    public ResponseEntity<Object> syncInstructions(
            @RequestBody(required = false) Map<String, Object> payload,
            HttpServletRequest request
    ) {
        String ip = request != null ? request.getRemoteAddr() : "127.0.0.1";
        return TaskController.toResponseEntity(handlers.syncInstructions(payload, ip));
    }

    @GetMapping("/plugins/catalog")
    public ResponseEntity<Object> getPluginCatalog(HttpServletRequest request) {
        String token = request != null ? request.getHeader(Constants.CLUSTER_TOKEN_HEADER) : null;
        return TaskController.toResponseEntity(handlers.getPluginCatalog(token));
    }

    @GetMapping("/plugins/files/{pluginId}/{fileName:.+}")
    public ResponseEntity<Object> downloadPluginArtifact(
            @PathVariable String pluginId,
            @PathVariable String fileName,
            HttpServletRequest request
    ) {
        String token = request != null ? request.getHeader(Constants.CLUSTER_TOKEN_HEADER) : null;
        return TaskController.toResponseEntity(handlers.downloadPluginArtifact(pluginId, fileName, token));
    }
}
