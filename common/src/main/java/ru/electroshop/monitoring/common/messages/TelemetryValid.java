package ru.electroshop.monitoring.common.messages;

import java.time.Instant;

/**
 * Topic telemetry.valid (processing -> diagnostics, ml-twin). Minute average per channel.
 * ts = start of the minute (model time). validity = "valid" | "invalid".
 * For an invalid minute value may be null (no valid samples) and reasonCode is set (invalid_reason.code).
 */
public record TelemetryValid(Instant ts, String equipmentId, String parameterCode, Double value,
                             String validity, String reasonCode, Boolean isCalculated) {
}
