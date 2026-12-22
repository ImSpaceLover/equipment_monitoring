package ru.electroshop.monitoring.common.messages;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;

/**
 * Topic ml.residual (ml-twin -> diagnostics). ts = start of the model hour.
 * Evidence of the level (nullable, absent in messages of older producers): exceedCount = the producer's number of
 * hours with |E| &gt; FIT in its window, windowSize = number of hourly observations in the window (&lt;= 6),
 * windowContinuous = the window holds 6 observations of consecutive model hours.
 */
public record MlResidual(Instant ts, String equipmentId, String modelVersion, Double predicted, Double measured,
                         @JsonProperty("E") Double E, Double fit, Integer level, Integer exceedCount,
                         Integer windowSize, Boolean windowContinuous) {

    /** Message without the window evidence (older producers). */
    public MlResidual(Instant ts, String equipmentId, String modelVersion, Double predicted, Double measured,
                      Double E, Double fit, Integer level) {
        this(ts, equipmentId, modelVersion, predicted, measured, E, fit, level, null, null, null);
    }
}
