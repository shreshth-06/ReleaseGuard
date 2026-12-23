package com.releaseguard.core.common;

import com.releaseguard.core.common.ApiError.FieldViolation;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;

public final class Checks {

    private static final Pattern CONTROL = Pattern.compile("[\\p{Cc}&&[^\\n\\r\\t]]");
    private static final Pattern LINE_BREAK = Pattern.compile("[\\n\\r\\t]");

    private final List<FieldViolation> errors;
    private final String prefix;

    public Checks() {
        this(new ArrayList<>(), "");
    }

    private Checks(List<FieldViolation> errors, String prefix) {
        this.errors = errors;
        this.prefix = prefix;
    }

    public Checks within(String object) {
        return new Checks(errors, prefix + object + ".");
    }

    public String line(String field, String value, int min, int max) {
        String text = text(field, value, min, max);
        if (LINE_BREAK.matcher(text).find()) {
            reject(field, "INVALID_CHARACTERS", "Use a single line.");
        }
        return text;
    }

    public String text(String field, String value, int min, int max) {
        String text = value == null ? "" : value.strip();
        int length = text.codePointCount(0, text.length());
        if (length == 0 && min > 0) {
            reject(field, "REQUIRED", "This is required.");
        } else if (length < min) {
            reject(field, "TOO_SHORT", "Use at least " + min + " characters.");
        } else if (length > max) {
            reject(field, "TOO_LONG", "Use at most " + max + " characters.");
        } else if (CONTROL.matcher(text).find()) {
            reject(field, "INVALID_CHARACTERS", "Remove the control characters.");
        }
        return text;
    }

    public <E extends Enum<E>> E choice(String field, String value, Class<E> type) {
        if (value == null || value.isBlank()) {
            reject(field, "REQUIRED", "This is required.");
            return null;
        }
        try {
            return Enum.valueOf(type, value.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            reject(field, "INVALID_VALUE", "Choose one of the listed values.");
            return null;
        }
    }

    public int number(String field, Integer value, int min, int max) {
        if (value == null) {
            reject(field, "REQUIRED", "This is required.");
            return min;
        }
        if (value < min || value > max) {
            reject(field, "OUT_OF_RANGE", "Use a number from " + min + " to " + max + ".");
        }
        return value;
    }

    public java.time.LocalDate day(String field, String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        if (value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) {
            try {
                return java.time.LocalDate.parse(value);
            } catch (java.time.DateTimeException e) {
                // Shreshth :: Refused below.
            }
        }
        reject(field, "INVALID_VALUE", "Give a day such as 2026-12-31.");
        return null;
    }

    public void version(Long given) {
        if (given == null) {
            reject("version", "REQUIRED", "Send the version you opened.");
        }
    }

    public void reject(String field, String code, String message) {
        errors.add(new FieldViolation(prefix + field, code, message));
    }

    public List<FieldViolation> found() {
        return List.copyOf(errors);
    }

    public void done() {
        if (!errors.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "Check the highlighted fields.",
                    List.copyOf(errors));
        }
    }
}
