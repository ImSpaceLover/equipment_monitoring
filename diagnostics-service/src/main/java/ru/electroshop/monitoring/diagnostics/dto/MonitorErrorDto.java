package ru.electroshop.monitoring.diagnostics.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

/** Error body of the monitor API; message is safe for display (no SQL, traces or raw payloads). */
public record MonitorErrorDto(String code, String message, @JsonInclude(JsonInclude.Include.ALWAYS) String field,
                              String correlationId) {
}
