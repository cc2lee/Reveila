package com.reveila.spring.system;

import com.reveila.server.api.ApiResult;
import com.reveila.server.api.ServerApiHandlers;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Thin Spring MVC adapter for {@code /api/tasks/**}, delegating to {@link ServerApiHandlers}.
 */
@RestController
@RequestMapping("/api/tasks")
public class TaskController {

    private final ServerApiHandlers handlers;

    public TaskController(ServerApiHandlers handlers) {
        this.handlers = handlers;
    }

    @GetMapping
    public ResponseEntity<Object> listTasks() {
        return toResponseEntity(handlers.listTasks());
    }

    @PostMapping("/{filename}")
    public ResponseEntity<Object> saveTask(@PathVariable String filename, @RequestBody String content) {
        return toResponseEntity(handlers.saveTask(filename, content));
    }

    @DeleteMapping("/{filename}")
    public ResponseEntity<Object> deleteTask(@PathVariable String filename) {
        return toResponseEntity(handlers.deleteTask(filename));
    }

    static ResponseEntity<Object> toResponseEntity(ApiResult result) {
        if (result.fileAttachment() != null) {
            MediaType mt = result.contentType() != null
                    ? MediaType.parseMediaType(result.contentType())
                    : MediaType.APPLICATION_OCTET_STREAM;
            return ResponseEntity.status(result.status())
                    .contentType(mt)
                    .header(HttpHeaders.CONTENT_DISPOSITION,
                            "attachment; filename=\"" + result.fileAttachment().getName() + "\"")
                    .body(new FileSystemResource(result.fileAttachment()));
        }
        MediaType mt = result.contentType() != null
                ? MediaType.parseMediaType(result.contentType())
                : MediaType.APPLICATION_JSON;
        return ResponseEntity.status(result.status())
                .contentType(mt)
                .body(result.body());
    }
}
