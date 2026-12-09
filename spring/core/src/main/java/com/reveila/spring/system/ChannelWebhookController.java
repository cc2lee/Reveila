package com.reveila.spring.system;

import com.reveila.server.api.ServerApiHandlers;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Thin Spring MVC adapter for {@code /api/channels/**}, delegating to {@link ServerApiHandlers}.
 */
@RestController
@RequestMapping("/api/channels")
public class ChannelWebhookController {

    private final ServerApiHandlers handlers;

    public ChannelWebhookController(ServerApiHandlers handlers) {
        this.handlers = handlers;
    }

    @GetMapping("/{channel}/webhook")
    public ResponseEntity<Object> verifyWebhook(
            @PathVariable("channel") String channel,
            @RequestParam(name = "hub.verify_token", required = false) String verifyToken,
            @RequestParam(name = "hub.challenge", required = false) String challenge,
            HttpServletRequest request
    ) {
        String ip = request != null ? request.getRemoteAddr() : "127.0.0.1";
        return TaskController.toResponseEntity(handlers.verifyChannelWebhook(channel, verifyToken, challenge, ip));
    }

    @PostMapping("/{channel}/webhook")
    public ResponseEntity<Object> receiveWebhook(
            @PathVariable("channel") String channel,
            @RequestParam(name = "autoReply", defaultValue = "false") boolean autoReply,
            @RequestBody(required = false) Map<String, Object> payload,
            HttpServletRequest request
    ) {
        String ip = request != null ? request.getRemoteAddr() : "127.0.0.1";
        return TaskController.toResponseEntity(handlers.receiveChannelWebhook(channel, autoReply, payload, ip));
    }
}
