package ru.electroshop.monitoring.collector.dto;

import java.time.Instant;

/** system_failure with its connection, channel, equipment and parameter (equipment/parameter may be null). */
public record FailureDto(long id, String kind, String status, Integer connectionId, String connectionName,
                         Integer channelId, String equipmentId, String parameterCode, String parameterName,
                         String description, Instant detectedAt, Instant resolvedAt, Integer confirmedBy,
                         String confirmedByLogin) {
}
