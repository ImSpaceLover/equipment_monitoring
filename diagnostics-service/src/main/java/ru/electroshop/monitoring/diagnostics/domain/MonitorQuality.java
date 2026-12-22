package ru.electroshop.monitoring.diagnostics.domain;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;

/** Quality and age rules of the monitor read model (Cobalt DATA-01, DATA-02, TIME-01). Pure, unit tested. */
public final class MonitorQuality {
    public static final String VALID = "valid";
    public static final String PARTIAL = "partial";
    public static final String RESTORED = "restored";
    public static final String INVALID = "invalid";
    public static final String MISSING = "missing";
    public static final String UNAVAILABLE = "unavailable";

    /** Minute data is stale when more than two nominal periods passed after the expected end of the sample. */
    public static final Duration MINUTE_STALE_AFTER = Duration.ofSeconds(2L * MonitorSignal.MINUTE);
    /** An expected completed ML hour is overdue after 15 model minutes. */
    public static final Duration ML_OVERDUE_AFTER = Duration.ofMinutes(15);

    private MonitorQuality() {
    }

    /**
     * Quality of a bucket: valid = every expected minute (hour) valid, partial = some valid, restored = only
     * restored data, missing = nothing usable.
     */
    public static String classify(int valid, int expected, int restored) {
        if (valid > 0 && valid >= expected) {
            return VALID;
        }
        if (valid > 0) {
            return PARTIAL;
        }
        if (restored > 0) {
            return RESTORED;
        }
        return MISSING;
    }

    /** Stale minute sample: (modelTo - (minute + 60 s)) &gt; 120 s; no watermark = not judged (false). */
    public static boolean minuteStale(Instant minute, Instant modelTo) {
        if (minute == null || modelTo == null) {
            return false;
        }
        Instant expectedEnd = minute.plusSeconds(MonitorSignal.MINUTE);
        return Duration.between(expectedEnd, modelTo).compareTo(MINUTE_STALE_AFTER) > 0;
    }

    /**
     * Stale ML output: the hour after the latest published hour H is complete at H + 2 h; it is overdue when
     * modelTo is more than 15 model minutes later (e.g. latest 10:00-11:00, at 12:16 the 11:00 output is overdue).
     */
    public static boolean hourStale(Instant hour, Instant modelTo) {
        if (hour == null || modelTo == null) {
            return false;
        }
        Instant nextExpected = hour.plus(Duration.ofHours(2));
        return Duration.between(nextExpected, modelTo).compareTo(ML_OVERDUE_AFTER) > 0;
    }

    /** Watermark: exclusive end of the latest completed telemetry minute (latest sampled minute + 1 min). */
    public static Instant watermark(Instant latestSampleMinute) {
        return latestSampleMinute == null ? null
                : latestSampleMinute.truncatedTo(ChronoUnit.MINUTES).plusSeconds(MonitorSignal.MINUTE);
    }

    /** Last completed model hour before the watermark: [trunc_hour(modelTo) - 1 h, trunc_hour(modelTo)). */
    public static Instant[] lastCompletedHour(Instant modelTo) {
        if (modelTo == null) {
            return null;
        }
        Instant to = modelTo.truncatedTo(ChronoUnit.HOURS);
        return new Instant[]{to.minus(Duration.ofHours(1)), to};
    }

    /** Natural order of equipment codes: TSN-2 before TSN-10; ties by plain string order. */
    public static final Comparator<String> NATURAL = MonitorQuality::naturalCompare;

    public static int naturalCompare(String a, String b) {
        int i = 0;
        int j = 0;
        while (i < a.length() && j < b.length()) {
            char ca = a.charAt(i);
            char cb = b.charAt(j);
            if (Character.isDigit(ca) && Character.isDigit(cb)) {
                int si = i;
                int sj = j;
                while (i < a.length() && Character.isDigit(a.charAt(i))) {
                    i++;
                }
                while (j < b.length() && Character.isDigit(b.charAt(j))) {
                    j++;
                }
                String na = a.substring(si, i).replaceFirst("^0+(?=.)", "");
                String nb = b.substring(sj, j).replaceFirst("^0+(?=.)", "");
                int c = na.length() != nb.length() ? Integer.compare(na.length(), nb.length()) : na.compareTo(nb);
                if (c != 0) {
                    return c;
                }
            } else {
                if (ca != cb) {
                    return Character.compare(ca, cb);
                }
                i++;
                j++;
            }
        }
        int c = Integer.compare(a.length() - i, b.length() - j);
        return c != 0 ? c : a.compareTo(b);
    }
}
