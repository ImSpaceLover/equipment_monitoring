package ru.electroshop.monitoring.diagnostics.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;

/**
 * One live value of the monitor snapshot. {@code value} (number, boolean for FANS_ON, or null), {@code quality} and
 * {@code stale} are always present; the other fields only when they apply: {@code ts} = real sample time (start of
 * the minute / model hour), {@code to} = exclusive end for interval readings, {@code sourceKey} for substitutions,
 * {@code effectiveFrom} for constants, {@code reason} for non-valid readings.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public class MonitorValueDto {
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public Object value;
    public Instant ts;
    public Instant to;
    public String source;
    public String sourceKey;
    public String quality;
    public boolean stale;
    public String reason;
    public Instant effectiveFrom;
    public String modelVersion;
    /** "legacy" for ML hours stored before ml_evidence existed (only calc_value is known). */
    public String provenance;
    /** E reconstructed as measured hourly mean minus stored prediction (legacy hours). */
    public Boolean derived;
    public Integer windowSize;
    public Boolean windowContinuous;

    public static MonitorValueDto unavailable(String source, String quality, String reason) {
        MonitorValueDto v = new MonitorValueDto();
        v.source = source;
        v.quality = quality;
        v.reason = reason;
        return v;
    }
}
