package ru.electroshop.monitoring.processing.dto;

import java.time.Instant;

public record MeasurementDto(int channelId, String equipmentId, String parameterCode, Instant ts, Double value,
                             String validity, String reasonCode, String reasonName) {
}
