package ru.electroshop.monitoring.diagnostics.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;
import java.util.List;

/** GET /api/diagnostics/thermal/{equipmentId}/history: points averaged into buckets of bucketSeconds. */
public record ThermalHistoryDto(String equipmentId, Instant from, Instant to, long bucketSeconds,
                                List<Point> points) {
    public record Point(Instant ts, Double thetaH, Double thetaOCalc, @JsonProperty("V") Double V,
                        @JsonProperty("L") Double L, Double remainingLifeH, Double remainingLifePct, Double topOil,
                        Double ambient, Double iHv) {
    }
}
