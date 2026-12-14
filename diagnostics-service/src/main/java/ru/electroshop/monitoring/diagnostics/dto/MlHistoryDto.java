package ru.electroshop.monitoring.diagnostics.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;
import java.util.List;

/** GET /api/diagnostics/ml/{equipmentId}/history: hourly prediction, measured TOP_OIL mean, E and level. */
public record MlHistoryDto(String equipmentId, Instant from, Instant to, String modelVersion, Double fit,
                           List<Point> points) {
    public record Point(Instant ts, Double predicted, Double measured, @JsonProperty("E") Double E, Integer level) {
    }
}
