package ru.electroshop.monitoring.collector.dto;

import java.time.Instant;

/** Row of the operator's channel table. status = ok | late | no_data (nothing received since start). */
public record ChannelStatusDto(int channelId, int connectionId, String equipmentId, String parameterCode,
                               String parameterName, String unit, String signalAddress, int maxDelayS,
                               Double lastValue, String lastText, String opcStatus, Instant lastSourceTs,
                               Instant lastReceivedAt, Double ageS, String status) {
}
