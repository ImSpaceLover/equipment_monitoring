package ru.electroshop.monitoring.common.messages;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;

/** Topic ml.residual (ml-twin -> diagnostics). ts = start of the model hour. */
public record MlResidual(Instant ts, String equipmentId, String modelVersion, Double predicted, Double measured,
                         @JsonProperty("E") Double E, Double fit, Integer level) {
}
