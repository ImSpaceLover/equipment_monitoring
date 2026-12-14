package ru.electroshop.monitoring.collector.dto;

import java.time.Instant;

public record SessionDto(long id, int connectionId, String connectionName, Instant connectedAt,
                         Instant disconnectedAt, Instant lastPacketAt, long packetsReceived) {
}
