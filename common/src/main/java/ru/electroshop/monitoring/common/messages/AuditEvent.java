package ru.electroshop.monitoring.common.messages;

import java.time.Instant;
import java.util.Map;

/** Topic audit (all -> auth). */
public record AuditEvent(Instant ts, String userLogin, String action, String objectType, Long objectId,
                         Map<String, Object> details) {
}
