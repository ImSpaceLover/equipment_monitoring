package ru.electroshop.monitoring.diagnostics.service;

import org.springframework.http.HttpStatus;

/**
 * Error of the monitor API with a machine-readable code and the offending request field; rendered as
 * {code, message, field, correlationId} by {@code controller.MonitorExceptionHandler}. Messages are safe (no SQL or traces).
 */
public class MonitorException extends RuntimeException {
    private final HttpStatus status;
    private final String code;
    private final String field;

    public MonitorException(HttpStatus status, String code, String message, String field) {
        super(message);
        this.status = status;
        this.code = code;
        this.field = field;
    }

    public static MonitorException badRequest(String code, String message, String field) {
        return new MonitorException(HttpStatus.BAD_REQUEST, code, message, field);
    }

    public static MonitorException unprocessable(String code, String message, String field) {
        return new MonitorException(HttpStatus.UNPROCESSABLE_ENTITY, code, message, field);
    }

    public static MonitorException notFound(String code, String message, String field) {
        return new MonitorException(HttpStatus.NOT_FOUND, code, message, field);
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }

    public String field() {
        return field;
    }
}
