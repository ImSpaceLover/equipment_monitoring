package ru.electroshop.monitoring.auth.dto;

import java.time.Instant;
import java.util.Map;

/** Row of GET /api/audit; userLogin/userFullName are null for system actions. */
public record AuditEntryDto(Long id, Instant ts, Integer userId, String userLogin, String userFullName,
                            String action, String objectType, Long objectId, Map<String, Object> details) {
}
