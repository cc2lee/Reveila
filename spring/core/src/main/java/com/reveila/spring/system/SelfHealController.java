package com.reveila.spring.system;

import com.reveila.server.api.ServerApiHandlers;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Thin Spring MVC adapter for {@code /api/heal/**}, delegating to {@link ServerApiHandlers}.
 */
@RestController
@RequestMapping("/api/heal")
public class SelfHealController {

    private final ServerApiHandlers handlers;

    public SelfHealController(ServerApiHandlers handlers) {
        this.handlers = handlers;
    }

    @GetMapping("/status")
    public ResponseEntity<Object> getStatus() {
        return TaskController.toResponseEntity(handlers.getHealStatus());
    }

    @PostMapping("/settings")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<Object> updateSettings(@RequestBody Map<String, Object> body) {
        return TaskController.toResponseEntity(handlers.updateHealSettings(body));
    }

    @GetMapping("/incidents")
    public ResponseEntity<Object> listIncidents(@RequestParam(required = false) String status) {
        return TaskController.toResponseEntity(handlers.listHealIncidents(status));
    }

    @GetMapping("/pending")
    public ResponseEntity<Object> listPending() {
        return TaskController.toResponseEntity(handlers.listPendingHeals());
    }

    @PostMapping("/approve/{incidentId}")
    public ResponseEntity<Object> approve(@PathVariable String incidentId) {
        return TaskController.toResponseEntity(handlers.approveHeal(incidentId));
    }

    @PostMapping("/reject/{incidentId}")
    public ResponseEntity<Object> reject(
            @PathVariable String incidentId,
            @RequestBody(required = false) Map<String, Object> body
    ) {
        String reason = body != null && body.get("reason") != null ? String.valueOf(body.get("reason")) : null;
        return TaskController.toResponseEntity(handlers.rejectHeal(incidentId, reason));
    }
}
