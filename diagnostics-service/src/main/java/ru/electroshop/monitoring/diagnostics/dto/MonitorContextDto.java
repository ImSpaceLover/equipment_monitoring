package ru.electroshop.monitoring.diagnostics.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * GET /api/diagnostics/monitor/{equipmentId}/context: rated power with provenance, per-key exclusive extents (null =
 * no data), nominal cadences, watermark, open warnings (existing WarningDto shape) of one page and the ML evidence
 * linked to them. Counts describe the complete open set, null when warnings are unavailable.
 */
public record MonitorContextDto(String equipmentId, String name, String location, RatedPower ratedPower,
                                Instant modelTo, Instant lastSampleTs, Map<String, Extent> extents,
                                Map<String, Integer> cadenceSeconds, boolean warningsAvailable, Integer activeCount,
                                Integer acknowledgedCount, List<WarningDto> warnings,
                                Map<String, Evidence> evidence, String nextCursor) {

    public record RatedPower(Double value, String unit, String source, Instant effectiveFrom) {
    }

    public record Extent(Instant from, Instant to) {
    }

    /** ml_evidence row that raised or escalated the warning (same TSN and model hour). */
    public record Evidence(Instant hour, String modelVersion, Double measured, Double predicted,
                           @JsonProperty("E") Double E, Double fit, Integer level, Integer exceedCount,
                           Integer windowSize, Boolean windowContinuous) {
    }
}
