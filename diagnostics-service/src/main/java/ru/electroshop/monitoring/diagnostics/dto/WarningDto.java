package ru.electroshop.monitoring.diagnostics.dto;

import java.time.Instant;

/**
 * Warning as returned by GET /api/diagnostics/warnings and pushed to /topic/warnings.
 * ruleCode = parameter code of the rule (THETA_H, TOP_OIL, ML_RESIDUAL_LEVEL, REMAINING_LIFE_PCT);
 * setpoint = threshold of the rule of the current level; ackUser = login.
 */
public record WarningDto(Long id, String equipmentId, String equipmentName, String source, String ruleCode,
                         String parameterName, Integer level, Double value, Double setpoint, Instant raisedAt,
                         Instant holdUntil, Instant resetAt, String status, String ackUser, Instant ackAt,
                         String mlModelVersion) {
}
