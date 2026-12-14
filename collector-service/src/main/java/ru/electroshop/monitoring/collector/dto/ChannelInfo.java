package ru.electroshop.monitoring.collector.dto;

/**
 * A configured channel joined with its equipment and parameter (loaded at startup).
 * Text channels (EVENT) carry the string value in TelemetryRaw.text.
 */
public record ChannelInfo(int id, int connectionId, String signalAddress, double scale, double offset, int maxDelayS,
                          String equipmentCode, String parameterCode, String parameterName, String unit,
                          String dataType) {
    public boolean isText() {
        return "text".equals(dataType) || "EVENT".equals(parameterCode);
    }
}
