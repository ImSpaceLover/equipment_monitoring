package ru.electroshop.monitoring.diagnostics.controller;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.TransactionException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import ru.electroshop.monitoring.diagnostics.dto.MonitorErrorDto;
import ru.electroshop.monitoring.diagnostics.service.MonitorException;

import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Error bodies of the monitor API (Cobalt API-03): {code, message, field, correlationId}, safe messages only (no SQL,
 * stack traces or raw payloads). The correlation id is taken from X-Correlation-Id / X-Request-Id when it is a plain
 * token, otherwise generated, and echoed in the X-Correlation-Id response header.
 */
@RestControllerAdvice(assignableTypes = MonitorController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
public class MonitorExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(MonitorExceptionHandler.class);
    private static final Pattern SAFE_ID = Pattern.compile("[A-Za-z0-9._\\-]{1,64}");
    static final String HEADER = "X-Correlation-Id";

    @ExceptionHandler(MonitorException.class)
    public ResponseEntity<MonitorErrorDto> monitor(MonitorException e, HttpServletRequest req,
                                                   HttpServletResponse res) {
        return body(e.status(), e.code(), e.getMessage(), e.field(), req, res);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<MonitorErrorDto> unreadable(HttpMessageNotReadableException e, HttpServletRequest req,
                                                      HttpServletResponse res) {
        return body(HttpStatus.BAD_REQUEST, "malformed_request", "Request body is not valid JSON of the expected "
                + "shape", null, req, res);
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<MonitorErrorDto> mediaType(HttpMediaTypeNotSupportedException e, HttpServletRequest req,
                                                     HttpServletResponse res) {
        return body(HttpStatus.BAD_REQUEST, "malformed_request", "Content-Type must be application/json", null,
                req, res);
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<MonitorErrorDto> mismatch(MethodArgumentTypeMismatchException e, HttpServletRequest req,
                                                    HttpServletResponse res) {
        return body(HttpStatus.BAD_REQUEST, "malformed_request", "Parameter has a wrong type", e.getName(), req, res);
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<MonitorErrorDto> denied(AccessDeniedException e, HttpServletRequest req,
                                                  HttpServletResponse res) {
        return body(HttpStatus.FORBIDDEN, "forbidden", "The monitor is available to ENGINEER and ADMIN", null,
                req, res);
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    public ResponseEntity<MonitorErrorDto> data(RuntimeException e, HttpServletRequest req, HttpServletResponse res) {
        ResponseEntity<MonitorErrorDto> r = body(HttpStatus.SERVICE_UNAVAILABLE, "data_unavailable",
                "Data service is temporarily unavailable", null, req, res);
        log.warn("Monitor {} {} failed [{}]: {}", req.getMethod(), req.getRequestURI(),
                r.getBody().correlationId(), e.getMessage());
        return r;
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<MonitorErrorDto> other(Exception e, HttpServletRequest req, HttpServletResponse res) {
        ResponseEntity<MonitorErrorDto> r = body(HttpStatus.INTERNAL_SERVER_ERROR, "internal_error",
                "Unexpected error", null, req, res);
        log.error("Monitor {} {} failed [{}]", req.getMethod(), req.getRequestURI(), r.getBody().correlationId(), e);
        return r;
    }

    private static ResponseEntity<MonitorErrorDto> body(HttpStatus status, String code, String message, String field,
                                                        HttpServletRequest req, HttpServletResponse res) {
        String id = correlationId(req);
        res.setHeader(HEADER, id);
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON)
                .body(new MonitorErrorDto(code, message, field, id));
    }

    static String correlationId(HttpServletRequest req) {
        for (String h : new String[]{HEADER, "X-Request-Id"}) {
            String v = req.getHeader(h);
            if (v != null && SAFE_ID.matcher(v).matches()) {
                return v;
            }
        }
        return UUID.randomUUID().toString();
    }
}
