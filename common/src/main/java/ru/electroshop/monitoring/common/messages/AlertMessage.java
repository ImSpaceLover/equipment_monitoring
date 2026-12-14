package ru.electroshop.monitoring.common.messages;

import java.time.Instant;

/**
 * Topic alerts (diagnostics -> report, WebSocket). alertId = warning.id.
 * ruleCode = parameter code of the rule (THETA_H, TOP_OIL, ML_RESIDUAL_LEVEL, REMAINING_LIFE_PCT).
 * status = active | acknowledged | reset.
 */
public record AlertMessage(Long alertId, Instant ts, String equipmentId, Integer level, String ruleCode,
                           Double value, Double setpoint, Instant holdUntil, String status) {
}
