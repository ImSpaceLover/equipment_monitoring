package ru.electroshop.monitoring.processing.dto;

import java.util.List;

/**
 * Body of POST {test-service}/internal/protocols/{id}/validation.
 * ok = no remarks; notes are informative (out-of-norm values) and do not block approval.
 */
public record ValidationResult(boolean ok, List<Remark> remarks, List<Note> notes) {
    public record Remark(String parameterCode, String reasonCode, String message) {
    }

    public record Note(String parameterCode, String message) {
    }
}
