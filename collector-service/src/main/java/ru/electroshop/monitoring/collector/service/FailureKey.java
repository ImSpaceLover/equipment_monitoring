package ru.electroshop.monitoring.collector.service;

/**
 * Identity of a supervision failure: kind "sensor" (one channel, channelId set) or kind "connection"
 * (no data from all channels of one equipment over one connection, channelId null).
 */
public record FailureKey(String kind, int connectionId, String equipmentCode, Integer channelId) {
    public static FailureKey sensor(int connectionId, String equipmentCode, int channelId) {
        return new FailureKey("sensor", connectionId, equipmentCode, channelId);
    }

    public static FailureKey equipment(int connectionId, String equipmentCode) {
        return new FailureKey("connection", connectionId, equipmentCode, null);
    }
}
