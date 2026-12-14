package ru.electroshop.monitoring.diagnostics.domain;

import ru.electroshop.monitoring.common.messages.TelemetryValid;
import ru.electroshop.monitoring.common.model.ParameterCodes;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;

/**
 * Collects the I_HV, AMBIENT and TOP_OIL minute values of one equipment (docs/DESIGN.md section 7):
 * a minute is complete when all three arrived (valid or invalid) or when a later minute appears; missing or
 * invalid I_HV / AMBIENT are replaced by the last known valid value. TOP_OIL is "measured" only when its minute
 * value is valid; if the minute has no TOP_OIL message at all, the last minute's state is kept (last known valid
 * value for up to {@link #TOP_OIL_CARRY_MINUTES} minutes, or calculated). Late messages of an already completed minute are ignored. Not thread-safe.
 */
public class MinuteAssembler {

    private enum Part { I_HV, AMBIENT, TOP_OIL }

    /** Inputs of one model minute. topOilMeasured == null means: use the calculated top-oil temperature. */
    public record MinuteInput(Instant ts, double iHv, double thetaA, Double topOilMeasured, String topOilReason,
                              boolean iHvFromLastKnown, boolean ambientFromLastKnown) {
    }

    private Instant current;
    private Instant lastCompleted;
    private final EnumSet<Part> received = EnumSet.noneOf(Part.class);
    private Double iHv;
    private Double ambient;
    private Double topOil;
    private boolean topOilSeen;
    private String topOilReason;
    private boolean iHvValid;
    private boolean ambientValid;

    private Double lastIHv;
    private Double lastAmbient;
    private Double lastTopOil;
    private String lastTopOilReason;
    private Instant lastTopOilTs;
    /** a measured TOP_OIL value is carried over minutes without a TOP_OIL message for at most this many minutes */
    public static final long TOP_OIL_CARRY_MINUTES = 5;
    private Instant lastMessageWall = Instant.now();

    /** @return completed minutes (0, 1 or 2) caused by this message */
    public List<MinuteInput> accept(TelemetryValid m) {
        Part part = partOf(m.parameterCode());
        List<MinuteInput> out = new ArrayList<>(2);
        if (part == null || m.ts() == null) {
            return out;
        }
        lastMessageWall = Instant.now();
        Instant minute = m.ts().truncatedTo(ChronoUnit.MINUTES);
        if (lastCompleted != null && !minute.isAfter(lastCompleted)) {
            return out; // late value of a computed minute
        }
        if (current != null && minute.isBefore(current)) {
            return out; // older than the minute being assembled
        }
        if (current != null && minute.isAfter(current)) {
            complete().ifPresent(out::add);
        }
        if (current == null) {
            start(minute);
        }
        boolean valid = "valid".equalsIgnoreCase(m.validity()) && m.value() != null && !m.value().isNaN();
        received.add(part);
        switch (part) {
            case I_HV -> {
                iHvValid = valid;
                iHv = valid ? m.value() : null;
            }
            case AMBIENT -> {
                ambientValid = valid;
                ambient = valid ? m.value() : null;
            }
            case TOP_OIL -> {
                topOilSeen = true;
                topOil = valid ? m.value() : null;
                topOilReason = valid ? null : (m.reasonCode() == null ? "INVALID" : m.reasonCode());
            }
        }
        if (received.size() == Part.values().length) {
            complete().ifPresent(out::add);
        }
        return out;
    }

    /** Completes the pending minute when no message arrived for {@code idleMillis} wall milliseconds. */
    public Optional<MinuteInput> flushIfIdle(long idleMillis) {
        if (current != null && Instant.now().toEpochMilli() - lastMessageWall.toEpochMilli() >= idleMillis) {
            return complete();
        }
        return Optional.empty();
    }

    public Instant pendingMinute() {
        return current;
    }

    private void start(Instant minute) {
        current = minute;
        received.clear();
        iHv = null;
        ambient = null;
        topOil = null;
        topOilSeen = false;
        topOilReason = null;
        iHvValid = false;
        ambientValid = false;
    }

    private Optional<MinuteInput> complete() {
        if (current == null) {
            return Optional.empty();
        }
        Instant ts = current;
        current = null;
        lastCompleted = ts;
        if (iHvValid) {
            lastIHv = iHv;
        }
        if (ambientValid) {
            lastAmbient = ambient;
        }
        if (topOilSeen) {
            lastTopOil = topOil;
            lastTopOilReason = topOilReason;
            lastTopOilTs = ts;
        } else if (lastTopOil != null && lastTopOilTs != null
                && ts.isAfter(lastTopOilTs.plus(TOP_OIL_CARRY_MINUTES, ChronoUnit.MINUTES))) {
            lastTopOil = null;
            lastTopOilReason = "NO_DATA";
        }
        if (lastIHv == null || lastAmbient == null) {
            return Optional.empty(); // never had valid load/ambient: nothing to calculate yet
        }
        return Optional.of(new MinuteInput(ts, lastIHv, lastAmbient, lastTopOil,
                lastTopOil == null ? (lastTopOilReason == null ? "NO_DATA" : lastTopOilReason) : null,
                !iHvValid, !ambientValid));
    }

    private static Part partOf(String code) {
        if (ParameterCodes.I_HV.equals(code)) {
            return Part.I_HV;
        }
        if (ParameterCodes.AMBIENT.equals(code)) {
            return Part.AMBIENT;
        }
        if (ParameterCodes.TOP_OIL.equals(code)) {
            return Part.TOP_OIL;
        }
        return null;
    }
}
