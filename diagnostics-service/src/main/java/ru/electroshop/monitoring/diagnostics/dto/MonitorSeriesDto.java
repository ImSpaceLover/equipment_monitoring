package ru.electroshop.monitoring.diagnostics.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** Response of POST /api/diagnostics/monitor/{equipmentId}/series: successful series and per-series errors. */
public record MonitorSeriesDto(String equipmentId, List<Series> series, List<SeriesError> errors) {

    /** reason = no_coverage (or no_event_coverage) for an entirely empty series with points = []. */
    public record Series(String windowId, String key, String unit, String source, String stat, int stepSeconds,
                         Instant from, Instant to, List<Point> points,
                         @JsonInclude(JsonInclude.Include.ALWAYS) String reason) {
    }

    public record SeriesError(String windowId, String key, String code, boolean retryable) {
    }

    /**
     * One bucket [ts, to). value/min/max are statistics of the valid minutes (invalid and restored excluded);
     * restoredValue = mean of restored minutes when the bucket holds only restored data. valid/expected/invalid/
     * restored count minutes (hours for ML keys). ML fields at one-hour buckets; coarser buckets report
     * mixedVersions / provenance instead of individual evidence.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static final class Point {
        public Instant ts;
        public Instant to;
        @JsonInclude(JsonInclude.Include.ALWAYS)
        public Double value;
        public Double min;
        public Double max;
        public String quality;
        public int valid;
        public int expected;
        public int invalid;
        public int restored;
        public Double restoredValue;
        public Integer changeCount;
        public String reason;
        /** Bucket extends beyond the requested window (hour-aligned ML edge): not reported as a value. */
        public Boolean edge;
        public String modelVersion;
        public Double fit;
        public Double measured;
        public Double predicted;
        @JsonProperty("E")
        public Double E;
        public Integer level;
        public Integer exceedCount;
        public Integer windowSize;
        public Boolean windowContinuous;
        public Boolean mixedVersions;
        public String provenance;
        public Boolean derived;
    }

    public static MonitorSeriesDto empty(String equipmentId) {
        return new MonitorSeriesDto(equipmentId, new ArrayList<>(), new ArrayList<>());
    }
}
