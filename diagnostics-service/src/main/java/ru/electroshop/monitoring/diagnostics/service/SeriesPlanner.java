package ru.electroshop.monitoring.diagnostics.service;

import ru.electroshop.monitoring.diagnostics.domain.MonitorSignal;
import ru.electroshop.monitoring.diagnostics.dto.MonitorSeriesRequest;

import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Set;

/**
 * Validation of a series request and choice of the bucket step per (window, key) (Cobalt DATA-03, API-02/03).
 * {@link #parse} reports malformed input (400), {@link #plan} invalid windows and resolutions (422).
 * Pure: no I/O, unit tested.
 */
public final class SeriesPlanner {
    /** Supported steps: 1, 5, 15, 30 min and 1, 2, 4, 6, 12, 24 h. */
    public static final int[] STEPS = {60, 300, 900, 1800, 3600, 7200, 14400, 21600, 43200, 86400};
    public static final int DEFAULT_MAX_POINTS = 240;
    public static final int MAX_MAX_POINTS = 1200;
    public static final int MAX_WINDOWS = 36;
    public static final int MAX_PAIRS = 36;
    public static final long MAX_BUCKETS = 10_000;
    public static final long MIN_DURATION_S = 60;
    public static final long MAX_DURATION_S = 31L * 24 * 3600;
    private static final int MAX_ID_LENGTH = 64;

    /** A syntactically valid window. */
    public record ParsedWindow(int index, String id, String compareTo, List<MonitorSignal> keys, Instant from,
                               Instant to, Integer stepSeconds, int maxPoints) {
        public long durationSeconds() {
            return Duration.between(from, to).getSeconds();
        }

        String field(String name) {
            return "windows[" + index + "]." + name;
        }
    }

    /** A window with the step chosen for each of its keys. */
    public record PlannedWindow(ParsedWindow window, LinkedHashMap<MonitorSignal, Integer> steps) {
        public String id() {
            return window.id();
        }

        public Instant from() {
            return window.from();
        }

        public Instant to() {
            return window.to();
        }
    }

    public record Plan(List<PlannedWindow> windows, int pairs, long buckets) {
    }

    private SeriesPlanner() {
    }

    /** 400 checks: structure, ids, allowlisted keys, timestamp syntax. */
    public static List<ParsedWindow> parse(MonitorSeriesRequest req) {
        if (req == null || req.windows() == null) {
            throw MonitorException.badRequest("malformed_request", "Request body must contain windows", "windows");
        }
        if (req.windows().isEmpty()) {
            throw MonitorException.badRequest("invalid_request", "At least one window is required", "windows");
        }
        if (req.windows().size() > MAX_WINDOWS) {
            throw MonitorException.unprocessable("too_many_series", "At most " + MAX_WINDOWS
                    + " windows per request", "windows");
        }
        List<ParsedWindow> out = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < req.windows().size(); i++) {
            MonitorSeriesRequest.Window w = req.windows().get(i);
            String prefix = "windows[" + i + "].";
            if (w == null) {
                throw MonitorException.badRequest("malformed_request", "Window must be an object", "windows[" + i + "]");
            }
            if (w.id() == null || w.id().isBlank() || w.id().length() > MAX_ID_LENGTH) {
                throw MonitorException.badRequest("invalid_request", "Window id is required (1.." + MAX_ID_LENGTH
                        + " characters)", prefix + "id");
            }
            if (!ids.add(w.id())) {
                throw MonitorException.badRequest("invalid_request", "Duplicate window id", prefix + "id");
            }
            if (w.keys() == null || w.keys().isEmpty()) {
                throw MonitorException.badRequest("invalid_request", "Window needs at least one key", prefix + "keys");
            }
            List<MonitorSignal> keys = new ArrayList<>();
            for (String k : w.keys()) {
                MonitorSignal s = MonitorSignal.of(k).filter(MonitorSignal::hasSeries).orElseThrow(() ->
                        MonitorException.badRequest("unknown_key", "Unknown or non-plottable key: "
                                + safe(k), prefix + "keys"));
                if (keys.contains(s)) {
                    throw MonitorException.badRequest("invalid_request", "Duplicate key " + s.name(), prefix + "keys");
                }
                keys.add(s);
            }
            Instant from = instant(w.from(), prefix + "from");
            Instant to = instant(w.to(), prefix + "to");
            int maxPoints = w.maxPoints() == null ? DEFAULT_MAX_POINTS : w.maxPoints();
            out.add(new ParsedWindow(i, w.id(), w.compareTo(), List.copyOf(keys), from, to, w.stepSeconds(),
                    maxPoints));
        }
        return out;
    }

    /**
     * 422 checks and step selection.
     *
     * @param limitTo latest allowed exclusive end (watermark, or latest data without watermark); null = no data
     */
    public static Plan plan(List<ParsedWindow> windows, Instant limitTo) {
        int pairs = windows.stream().mapToInt(w -> w.keys().size()).sum();
        if (pairs > MAX_PAIRS) {
            throw MonitorException.unprocessable("too_many_series", "At most " + MAX_PAIRS
                    + " (window, key) pairs per request, got " + pairs, "windows");
        }
        Map<String, PlannedWindow> byId = new HashMap<>();
        List<PlannedWindow> out = new ArrayList<>();
        long buckets = 0;
        for (ParsedWindow w : windows) {
            validateWindow(w, limitTo);
            PlannedWindow ref = null;
            if (w.compareTo() != null) {
                ref = byId.get(w.compareTo());
                if (ref == null) {
                    throw MonitorException.unprocessable("invalid_window",
                            "compareTo must reference an earlier window of the request", w.field("compareTo"));
                }
                if (ref.window().durationSeconds() != w.durationSeconds()) {
                    throw MonitorException.unprocessable("invalid_window",
                            "Window must have the same duration as the referenced window", w.field("to"));
                }
            }
            LinkedHashMap<MonitorSignal, Integer> steps = new LinkedHashMap<>();
            for (MonitorSignal k : w.keys()) {
                Integer refStep = ref == null ? null : ref.steps().get(k);
                int step = refStep != null ? refStep : step(w, k);
                steps.put(k, step);
                buckets += bucketCount(k, w.from(), w.to(), step);
            }
            PlannedWindow p = new PlannedWindow(w, steps);
            byId.put(w.id(), p);
            out.add(p);
        }
        if (buckets > MAX_BUCKETS) {
            throw MonitorException.unprocessable("too_many_points", "The request needs " + buckets
                    + " buckets, at most " + MAX_BUCKETS + ": use a coarser step or fewer series", "windows");
        }
        return new Plan(out, pairs, buckets);
    }

    static void validateWindow(ParsedWindow w, Instant limitTo) {
        if (!minuteAligned(w.from())) {
            throw MonitorException.unprocessable("invalid_window", "from must be aligned to a whole minute",
                    w.field("from"));
        }
        if (!minuteAligned(w.to())) {
            throw MonitorException.unprocessable("invalid_window", "to must be aligned to a whole minute",
                    w.field("to"));
        }
        if (!w.from().isBefore(w.to())) {
            throw MonitorException.unprocessable("invalid_window", "from must be before to", w.field("to"));
        }
        long d = w.durationSeconds();
        if (d < MIN_DURATION_S || d > MAX_DURATION_S) {
            throw MonitorException.unprocessable("invalid_window", "Duration must be 1 minute .. 31 days",
                    w.field("to"));
        }
        if (limitTo == null) {
            throw MonitorException.unprocessable("invalid_window", "No data is available for this equipment",
                    w.field("to"));
        }
        if (w.to().isAfter(limitTo)) {
            throw MonitorException.unprocessable("invalid_window", "to must not be later than " + limitTo,
                    w.field("to"));
        }
        if (w.maxPoints() < 1 || w.maxPoints() > MAX_MAX_POINTS) {
            throw MonitorException.unprocessable("invalid_resolution", "maxPoints must be 1.." + MAX_MAX_POINTS,
                    w.field("maxPoints"));
        }
        if (w.stepSeconds() != null) {
            if (!supported(w.stepSeconds())) {
                throw MonitorException.unprocessable("invalid_resolution",
                        "stepSeconds must be one of 60, 300, 900, 1800, 3600, 7200, 14400, 21600, 43200, 86400",
                        w.field("stepSeconds"));
            }
            if (ceilDiv(d, w.stepSeconds()) > w.maxPoints()) {
                throw MonitorException.unprocessable("too_many_points", "stepSeconds " + w.stepSeconds()
                        + " gives more than maxPoints buckets", w.field("stepSeconds"));
            }
        }
    }

    /** Step of one key of a window: requested or the smallest supported one within maxPoints; ML >= 1 h. */
    static int step(ParsedWindow w, MonitorSignal key) {
        if (w.stepSeconds() != null) {
            return key.hourly() ? Math.max(w.stepSeconds(), MonitorSignal.HOUR) : w.stepSeconds();
        }
        OptionalInt s = key.hourly() ? autoHourlyStep(w.from(), w.to(), w.maxPoints())
                : autoStep(w.durationSeconds(), w.maxPoints());
        return s.orElseThrow(() -> MonitorException.unprocessable("too_many_points",
                "No supported step gives at most maxPoints buckets for " + key.name(), w.field("maxPoints")));
    }

    /** Smallest supported step with ceil(duration / step) &lt;= maxPoints. */
    public static OptionalInt autoStep(long durationSeconds, int maxPoints) {
        for (int s : STEPS) {
            if (ceilDiv(durationSeconds, s) <= maxPoints) {
                return OptionalInt.of(s);
            }
        }
        return OptionalInt.empty();
    }

    /** Smallest supported step &gt;= 1 h whose whole-hour buckets (partial edges included) fit maxPoints. */
    public static OptionalInt autoHourlyStep(Instant from, Instant to, int maxPoints) {
        for (int s : STEPS) {
            if (s >= MonitorSignal.HOUR && hourlyBucketCount(from, to, s) <= maxPoints) {
                return OptionalInt.of(s);
            }
        }
        return OptionalInt.empty();
    }

    /** Number of output buckets of a key: minute data from the window start, ML on whole UTC hours. */
    public static long bucketCount(MonitorSignal key, Instant from, Instant to, int step) {
        return key.hourly() ? hourlyBucketCount(from, to, step) : ceilDiv(Duration.between(from, to).getSeconds(), step);
    }

    /** Buckets of an hourly key: origin = start of the UTC hour of from, step a multiple of 1 h. */
    public static long hourlyBucketCount(Instant from, Instant to, int step) {
        return ceilDiv(Duration.between(hourOrigin(from), to).getSeconds(), step);
    }

    public static Instant hourOrigin(Instant from) {
        return from.truncatedTo(ChronoUnit.HOURS);
    }

    public static boolean supported(int step) {
        for (int s : STEPS) {
            if (s == step) {
                return true;
            }
        }
        return false;
    }

    public static boolean minuteAligned(Instant t) {
        return t.getNano() == 0 && Math.floorMod(t.getEpochSecond(), 60) == 0;
    }

    static long ceilDiv(long a, long b) {
        return Math.floorDiv(a + b - 1, b);
    }

    private static Instant instant(String s, String field) {
        if (s == null || s.isBlank()) {
            throw MonitorException.badRequest("malformed_request", "Timestamp is required", field);
        }
        try {
            return Instant.parse(s);
        } catch (DateTimeParseException e) {
            throw MonitorException.badRequest("malformed_request", "Timestamp must be ISO-8601 UTC, e.g. "
                    + "2026-07-10T03:00:00Z", field);
        }
    }

    private static String safe(String k) {
        if (k == null) {
            return "null";
        }
        String t = k.length() > 40 ? k.substring(0, 40) + "..." : k;
        return t.replaceAll("[^A-Za-z0-9_\\-]", "?");
    }
}
