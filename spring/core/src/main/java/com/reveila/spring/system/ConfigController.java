package com.reveila.spring.system;

import com.reveila.server.api.ServerApiHandlers;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Thin Spring MVC adapter for {@code /api/config/**}, delegating to {@link ServerApiHandlers}.
 */
@RestController
@RequestMapping("/api/config")
public class ConfigController {

    private final ServerApiHandlers handlers;

    public ConfigController(ServerApiHandlers handlers) {
        this.handlers = handlers;
    }

    @GetMapping("/ui")
    public ResponseEntity<Object> getUiConfig(@RequestParam(required = false) String tableId) {
        return TaskController.toResponseEntity(handlers.getUiConfig(tableId));
    }
}
