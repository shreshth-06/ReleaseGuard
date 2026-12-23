package com.releaseguard.core.common;

import com.releaseguard.core.common.ApiError.FieldViolation;
import java.util.List;
import org.springframework.http.HttpStatus;

public class ApiException extends RuntimeException {

    private final HttpStatus status;
    private final String code;
    private final List<FieldViolation> fieldErrors;

    public ApiException(HttpStatus status, String code, String message, List<FieldViolation> fieldErrors) {
        super(message);
        this.status = status;
        this.code = code;
        this.fieldErrors = fieldErrors;
    }

    public ApiException(HttpStatus status, String code, String message) {
        this(status, code, message, List.of());
    }

    // Shreshth :: Also used for another workspace's records, so their existence is never revealed.
    public static ApiException notFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "This record does not exist or is not available to you.");
    }

    public static ApiException forbidden() {
        return new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Your role does not allow this.");
    }

    public static ApiException conflict(String code, String message) {
        return new ApiException(HttpStatus.CONFLICT, code, message);
    }

    public static ApiException stale() {
        return conflict("STALE_UPDATE", "Someone else changed this since you opened it. Reload it and try again.");
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }

    public List<FieldViolation> fieldErrors() {
        return fieldErrors;
    }
}
