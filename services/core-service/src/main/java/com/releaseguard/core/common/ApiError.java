package com.releaseguard.core.common;

import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.List;
import org.springframework.http.HttpStatusCode;

public record ApiError(Instant timestamp, int status, String code, String message,
                       List<FieldViolation> fieldErrors, String correlationId) {

    public record FieldViolation(String field, String code, String message) {
    }

    public static ApiError of(HttpStatusCode status, String code, String message, HttpServletRequest request) {
        return of(status, code, message, List.of(), request);
    }

    public static ApiError of(HttpStatusCode status, String code, String message, List<FieldViolation> fieldErrors,
                              HttpServletRequest request) {
        return new ApiError(Instant.now(), status.value(), code, message, fieldErrors,
                (String) request.getAttribute(CorrelationIdFilter.KEY));
    }
}
