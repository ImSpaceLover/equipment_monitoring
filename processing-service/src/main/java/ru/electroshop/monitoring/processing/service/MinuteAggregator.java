package ru.electroshop.monitoring.processing.service;

import ru.electroshop.monitoring.common.messages.TelemetryValid;
import ru.electroshop.monitoring.common.model.ReasonCodes;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Minute buckets per channel (DESIGN section 7): a bucket (minute of the model time ts) is flushed when a value of
 * another minute arrives on the channel, or when it got no value for idle wall milliseconds. Flushed bucket ->
 * TelemetryValid with ts = minute start and value = mean of the valid samples; without valid samples value = null,
 * validity = invalid, reasonCode = reason of the last invalid sample. Not thread safe.
 */
public class MinuteAggregator {

    private static final class Bucket {
        final String equipmentId;
        final String parameterCode;
        final Instant minute;
        double sum;
        int count;
        String lastInvalidReason;
        long lastUpdateWallMs;

        Bucket(String equipmentId, String parameterCode, Instant minute) {
            this.equipmentId = equipmentId;
            this.parameterCode = parameterCode;
            this.minute = minute;
        }

        TelemetryValid toMessage() {
            if (count > 0) {
                return new TelemetryValid(minute, equipmentId, parameterCode, sum / count, "valid", null, false);
            }
            return new TelemetryValid(minute, equipmentId, parameterCode, null, "invalid",
                    lastInvalidReason != null ? lastInvalidReason : ReasonCodes.NO_VALID_DATA, false);
        }
    }

    private final Map<Integer, Bucket> buckets = new HashMap<>();

    /** Adds a sample; returns the bucket flushed because the minute changed (empty list if none). */
    public List<TelemetryValid> add(int channelId, String equipmentId, String parameterCode, Instant ts, Double value,
                                    boolean valid, String reasonCode, long wallMs) {
        Instant minute = ts.truncatedTo(ChronoUnit.MINUTES);
        List<TelemetryValid> out = new ArrayList<>(1);
        Bucket b = buckets.get(channelId);
        if (b != null && !b.minute.equals(minute)) {
            out.add(b.toMessage());
            b = null;
        }
        if (b == null) {
            b = new Bucket(equipmentId, parameterCode, minute);
            buckets.put(channelId, b);
        }
        if (valid && value != null) {
            b.sum += value;
            b.count++;
        } else {
            b.lastInvalidReason = reasonCode;
        }
        b.lastUpdateWallMs = wallMs;
        return out;
    }

    /** Flushes buckets without new values for at least idleMs wall milliseconds. */
    public List<TelemetryValid> flushIdle(long wallMs, long idleMs) {
        List<TelemetryValid> out = new ArrayList<>();
        Iterator<Bucket> it = buckets.values().iterator();
        while (it.hasNext()) {
            Bucket b = it.next();
            if (wallMs - b.lastUpdateWallMs >= idleMs) {
                out.add(b.toMessage());
                it.remove();
            }
        }
        return out;
    }

    public List<TelemetryValid> flushAll() {
        List<TelemetryValid> out = buckets.values().stream().map(Bucket::toMessage).toList();
        buckets.clear();
        return out;
    }

    public int size() {
        return buckets.size();
    }
}
