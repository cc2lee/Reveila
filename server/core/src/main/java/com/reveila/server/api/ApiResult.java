package com.reveila.server.api;

import java.io.File;
import java.util.Map;

/**
 * Framework-agnostic HTTP response envelope returned by {@link ServerApiHandlers}.
 * Translated to Ktor {@code call.respond(...)} or Spring {@code ResponseEntity} by each host shell.
 */
public record ApiResult(
        int status,
        Object body,
        String contentType,
        File fileAttachment
) {
    public static ApiResult ok(Object body) {
        return new ApiResult(200, body, "application/json", null);
    }

    public static ApiResult okText(String text) {
        return new ApiResult(200, text, "text/plain", null);
    }

    public static ApiResult okRawJson(String json) {
        return new ApiResult(200, json, "application/json", null);
    }

    public static ApiResult file(File file, String contentType) {
        return new ApiResult(200, null, contentType, file);
    }

    public static ApiResult status(int status, Object body) {
        return new ApiResult(status, body, "application/json", null);
    }

    public static ApiResult badRequest(String error) {
        return new ApiResult(400, Map.of("error", error), "application/json", null);
    }

    public static ApiResult forbidden(String error) {
        return new ApiResult(403, Map.of("error", error), "application/json", null);
    }

    public static ApiResult notFound(String error) {
        return new ApiResult(404, Map.of("error", error), "application/json", null);
    }
}
