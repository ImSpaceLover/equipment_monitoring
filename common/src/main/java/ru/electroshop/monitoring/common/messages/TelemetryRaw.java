package ru.electroshop.monitoring.common.messages;

import java.time.Instant;

/**
 * Topic telemetry.raw (collector -> processing). One OPC UA value.
 * ts is the OPC UA source timestamp (model time of the emulator).
 * value: numeric value after channel scale/offset (Boolean -> 1/0); null for string signals.
 * opcStatus: "Good" or the OPC UA status name/hex (anything else than "Good" is treated as bad).
 * text: optional, raw string value for String signals (EVENT JSON); extension of the spec contract.
 */
public record TelemetryRaw(Instant ts, String equipmentId, Integer channelId, String parameterCode,
                           Double value, String opcStatus, String text) {
}
