package ru.electroshop.monitoring.diagnostics.dto;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * GET /api/diagnostics/thermal/{equipmentId}/explain: the full calculation of one model minute.
 * source = "memory" (exact step kept in memory) or "recomputed" (reconstructed from stored values).
 */
public record ExplainDto(String equipmentId, Instant ts, String source, String standard, Map<String, Object> method,
                         Map<String, Object> inputs, Map<String, Object> constants,
                         Map<String, Object> previousState, Map<String, Object> intermediate,
                         Map<String, Object> results, List<String> formulas, List<String> notes) {
}
