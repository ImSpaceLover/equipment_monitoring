package ru.electroshop.monitoring.collector.dto;

import java.time.Instant;

public record ConnectionDto(int id, String name, String protocol, String address, String effectiveAddress,
                            Integer pollPeriodS, boolean isActive, boolean connected, Long currentSessionId,
                            Instant connectedSince, int channels) {
}
