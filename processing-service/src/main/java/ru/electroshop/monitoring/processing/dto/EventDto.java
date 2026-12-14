package ru.electroshop.monitoring.processing.dto;

import java.math.BigDecimal;
import java.time.Instant;

public record EventDto(long id, String equipmentId, String eventType, String eventTypeName, Instant ts,
                       BigDecimal value, String recordPath) {
}
