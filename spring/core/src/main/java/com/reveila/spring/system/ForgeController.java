package com.reveila.spring.system;

import com.reveila.server.api.ServerApiHandlers;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Thin Spring MVC adapter for {@code /api/forge/**}, delegating to {@link ServerApiHandlers}.
 */
@RestController
@RequestMapping("/api/forge")
public class ForgeController {

    private final ServerApiHandlers handlers;

    public ForgeController(ServerApiHandlers handlers) {
        this.handlers = handlers;
    }

    @GetMapping("/status")
    public ResponseEntity<Object> getStatus() {
        return TaskController.toResponseEntity(handlers.getForgeStatus());
    }

    @PostMapping("/settings")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<Object> updateSettings(@RequestBody Map<String, Object> body) {
        return TaskController.toResponseEntity(handlers.updateForgeSettings(body));
    }

    @GetMapping("/pending")
    public ResponseEntity<Object> listPending() {
        return TaskController.toResponseEntity(handlers.listPendingForgedPlugins());
    }

    @GetMapping("/plugins")
    public ResponseEntity<Object> listPlugins() {
        return TaskController.toResponseEntity(handlers.listForgedPlugins());
    }

    @GetMapping("/plugins/{pluginId}")
    public ResponseEntity<Object> getDetail(@PathVariable String pluginId) {
        return TaskController.toResponseEntity(handlers.getForgedPluginDetail(pluginId));
    }

    @PostMapping("/approve/{pluginId}")
    public ResponseEntity<Object> approve(@PathVariable String pluginId) {
        return TaskController.toResponseEntity(handlers.approveForgedPlugin(pluginId));
    }

    @PostMapping("/reject/{pluginId}")
    public ResponseEntity<Object> reject(
            @PathVariable String pluginId,
            @RequestBody(required = false) Map<String, Object> body
    ) {
        String reason = body != null && body.get("reason") != null ? String.valueOf(body.get("reason")) : null;
        return TaskController.toResponseEntity(handlers.rejectForgedPlugin(pluginId, reason));
    }

    @DeleteMapping("/plugins/{pluginId}")
    public ResponseEntity<Object> uninstall(@PathVariable String pluginId) {
        return TaskController.toResponseEntity(handlers.uninstallForgedPlugin(pluginId));
    }
}
