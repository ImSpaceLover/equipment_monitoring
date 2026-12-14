package ru.electroshop.monitoring.common.messages;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;

/**
 * Topic thermal.calc (diagnostics -> WebSocket, report).
 * thetaOSource = "measured" | "calculated". Extra fields k, thetaA, thetaOCalc, remainingLifePct are extensions.
 */
public record ThermalCalc(Instant ts, String equipmentId, Double thetaO, String thetaOSource, Double thetaH,
                          @JsonProperty("V") Double V, @JsonProperty("L") Double L, Double remainingLifeH,
                          Double k, Double thetaA, Double thetaOCalc, Double remainingLifePct) {
}
