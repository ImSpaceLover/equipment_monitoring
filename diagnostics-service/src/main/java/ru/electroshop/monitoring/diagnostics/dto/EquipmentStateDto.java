package ru.electroshop.monitoring.diagnostics.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;

/** Card of one TSN for GET /api/diagnostics/equipment. */
public record EquipmentStateDto(String code, String name, Instant ts, Double thetaO, String thetaOSource,
                                Double thetaH, @JsonProperty("V") Double V, @JsonProperty("L") Double L,
                                Double remainingLifeH, Double remainingLifePct, Double k, Double thetaA,
                                Double thetaOCalc, int warningLevel, MlState ml) {

    /** Latest ML residual (E may be null when only stored values are known). */
    public record MlState(Instant ts, @JsonProperty("E") Double E, Double fit, Integer level, String modelVersion,
                          Double predicted, Double measured) {
    }
}
