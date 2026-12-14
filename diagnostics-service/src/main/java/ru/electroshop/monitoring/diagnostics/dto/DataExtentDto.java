package ru.electroshop.monitoring.diagnostics.dto;

import java.time.Instant;

/**
 * GET /api/diagnostics/thermal/{equipmentId}/extent: model-time span of the stored data of one unit.
 * from/to = first/last minute of the thermal calculation (IEC60076_7_DIFF), mlFrom/mlTo = first/last hourly
 * ML_TOPOIL row; null when there are none.
 */
public record DataExtentDto(String equipmentId, Instant from, Instant to, Instant mlFrom, Instant mlTo) {
}
