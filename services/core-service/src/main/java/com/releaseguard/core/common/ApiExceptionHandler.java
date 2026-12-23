package com.releaseguard.core.common;

import com.releaseguard.core.common.ApiError.FieldViolation;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import org.hibernate.exception.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.RedisSystemException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

@RestControllerAdvice
class ApiExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Map<String, FieldViolation> DUPLICATES = Map.of(
            "uq_project_name", new FieldViolation("name", "DUPLICATE", "Another project already uses this name."),
            "uq_project_key", new FieldViolation("projectKey", "DUPLICATE", "Another project already uses this key."),
            "uq_environment_name", new FieldViolation("name", "DUPLICATE", "This project already has that environment."),
            "uq_membership", new FieldViolation("email", "DUPLICATE", "This person is already a member."),
            "uq_user_email", new FieldViolation("email", "DUPLICATE", "This person was just added. Try again."));
    static final String OUTAGE = "DEPENDENCY_UNAVAILABLE";
    static final String OUTAGE_MESSAGE = "A required service is unavailable. Try again shortly.";
    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception ex, Object body, HttpHeaders headers,
                                                             HttpStatusCode status, WebRequest request) {
        HttpStatus known = HttpStatus.resolve(status.value());
        String code = known == null ? "REQUEST_FAILED" : known.name();
        String message = known == null ? "The request failed." : known.getReasonPhrase();
        return ResponseEntity.status(status).headers(headers)
                .body(ApiError.of(status, code, message, ((ServletWebRequest) request).getRequest()));
    }

    @ExceptionHandler(ApiException.class)
    ResponseEntity<ApiError> refused(ApiException ex, HttpServletRequest request) {
        return ResponseEntity.status(ex.status())
                .body(ApiError.of(ex.status(), ex.code(), ex.getMessage(), ex.fieldErrors(), request));
    }

    @ExceptionHandler(OptimisticLockingFailureException.class)
    ResponseEntity<ApiError> concurrent(OptimisticLockingFailureException ex, HttpServletRequest request) {
        return refused(ApiException.stale(), request);
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    ResponseEntity<ApiError> integrity(DataIntegrityViolationException ex, HttpServletRequest request) {
        String constraint = null;
        for (Throwable t = ex; t != null && constraint == null; t = t.getCause()) {
            if (t instanceof ConstraintViolationException violation) {
                constraint = violation.getConstraintName();
            }
        }
        FieldViolation field = constraint == null ? null : DUPLICATES.get(constraint);
        if (field == null) {
            return unexpected(ex, request);
        }
        return refused(new ApiException(HttpStatus.CONFLICT, "DUPLICATE", field.message(), List.of(field)), request);
    }

    @ExceptionHandler({DataAccessResourceFailureException.class, QueryTimeoutException.class,
            RedisSystemException.class, CannotCreateTransactionException.class})
    ResponseEntity<ApiError> dependency(Exception ex, HttpServletRequest request) {
        log.error("A required service is unavailable", ex);
        return refused(new ApiException(HttpStatus.SERVICE_UNAVAILABLE, OUTAGE, OUTAGE_MESSAGE), request);
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ApiError> unexpected(Exception ex, HttpServletRequest request) {
        log.error("Unhandled error", ex);
        return ResponseEntity.internalServerError().body(ApiError.of(HttpStatus.INTERNAL_SERVER_ERROR,
                "INTERNAL_ERROR", "Something went wrong. Quote the correlation ID when reporting it.", request));
    }
}
