package ru.electroshop.monitoring.diagnostics.dto;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * GET /api/diagnostics/monitor/snapshot: all accessible TSN in one consistent read. modelTo = fleet watermark
 * (exclusive end of the latest completed telemetry minute), null without telemetry; eventHour = last completed model
 * hour used for EVENT_COUNT of every row, null without watermark.
 */
public record MonitorSnapshotDto(String revision, Instant serverTime, Instant modelTo, int total,
                                 boolean warningsAvailable, Interval eventHour, List<Row> rows) {

    public record Interval(Instant from, Instant to) {
    }

    /** Counts and maxActiveLevel are null when the warning state is unknown (warningsAvailable = false). */
    public record Row(String equipmentId, String name, String location, Integer activeCount,
                      Integer acknowledgedCount, Integer maxActiveLevel, Instant lastSampleTs,
                      Map<String, MonitorValueDto> values) {
    }
}
