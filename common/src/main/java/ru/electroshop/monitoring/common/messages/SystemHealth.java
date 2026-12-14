package ru.electroshop.monitoring.common.messages;

import java.time.Instant;

/**
 * Topic system.health (collector, processing -> diagnostics; collector also stores non-collector kinds).
 * kind = NO_DATA | RESTORED | STORAGE_ERROR | SERVICE_DOWN. ts = wall-clock time.
 * failureId, equipmentId, parameterCode, description are extensions (failureId is set by collector once stored).
 */
public record SystemHealth(Instant ts, String source, String kind, Integer channelId, Long failureId,
                           String equipmentId, String parameterCode, String description) {
}
