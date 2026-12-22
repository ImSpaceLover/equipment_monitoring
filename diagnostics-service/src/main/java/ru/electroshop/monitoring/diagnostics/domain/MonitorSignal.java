package ru.electroshop.monitoring.diagnostics.domain;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Signal catalog of the engineer monitor (Cobalt spec section 09): stable keys in overview order (3 groups x 6) plus
 * the column-only passport key RATED_POWER_MVA. Unit and statistic are canonical and part of the API contract.
 */
public enum MonitorSignal {
    TOP_OIL("temp", "degC", 1, "asutp", Stat.MEAN, Kind.NUMBER, Store.MEASUREMENT),
    THETA_H("temp", "degC", 1, "thermal", Stat.MEAN, Kind.NUMBER, Store.THERMAL),
    AMBIENT("temp", "degC", 1, "asutp", Stat.MEAN, Kind.NUMBER, Store.MEASUREMENT),
    THETA_O_CALC("temp", "degC", 1, "thermal", Stat.MEAN, Kind.NUMBER, Store.THERMAL),
    ML_PREDICTED("temp", "degC", 2, "ml", Stat.MEAN, Kind.NUMBER, Store.ML),
    E("temp", "degC", 2, "ml", Stat.MEAN, Kind.NUMBER, Store.ML),
    I_HV("load", "A", 0, "asutp", Stat.MEAN, Kind.NUMBER, Store.MEASUREMENT),
    U_LV("load", "kV", 2, "asutp", Stat.MEAN, Kind.NUMBER, Store.MEASUREMENT),
    K("load", "ratio", 2, "derived", Stat.MEAN, Kind.NUMBER, Store.DERIVED_K),
    TAP_POS("load", "position", 0, "asutp", Stat.LAST, Kind.STEP, Store.MEASUREMENT),
    FANS_ON("load", "bool", 0, "asutp", Stat.LAST, Kind.STEP, Store.MEASUREMENT),
    EVENT_COUNT("load", "events", 0, "asutp", Stat.COUNT, Kind.COUNT, Store.EVENTS),
    ML_RESIDUAL_LEVEL("diag", "level", 0, "ml", Stat.MAX, Kind.STEP, Store.ML),
    ML_EXCEED_HOURS("diag", "h", 0, "ml", Stat.LAST, Kind.STEP, Store.ML),
    V("diag", "ratio", 2, "thermal", Stat.MEAN, Kind.NUMBER, Store.THERMAL),
    L("diag", "min", 0, "thermal", Stat.LAST, Kind.NUMBER, Store.THERMAL),
    REMAINING_LIFE("diag", "h", 0, "thermal", Stat.LAST, Kind.NUMBER, Store.THERMAL),
    REMAINING_LIFE_PCT("diag", "pct", 0, "thermal", Stat.LAST, Kind.NUMBER, Store.THERMAL),
    /** Column only (no series): effective-dated passport value, source from parameter_value.source. */
    RATED_POWER_MVA("passport", "MVA", 0, "passport", Stat.LAST, Kind.NUMBER, Store.PASSPORT);

    /** History statistic of a bucket. */
    public enum Stat {
        MEAN("mean"), LAST("last"), MAX("max"), COUNT("count");

        private final String json;

        Stat(String json) {
            this.json = json;
        }

        public String json() {
            return json;
        }
    }

    public enum Kind { NUMBER, STEP, COUNT }

    /** Where the values come from. */
    public enum Store { MEASUREMENT, THERMAL, ML, DERIVED_K, EVENTS, PASSPORT }

    /** Nominal cadence of minute data and of the hourly ML output, seconds. */
    public static final int MINUTE = 60;
    public static final int HOUR = 3600;

    private static final Map<String, MonitorSignal> BY_KEY;

    static {
        Map<String, MonitorSignal> m = new LinkedHashMap<>();
        for (MonitorSignal s : values()) {
            m.put(s.name(), s);
        }
        BY_KEY = Collections.unmodifiableMap(m);
    }

    private final String group;
    private final String unit;
    private final int precision;
    private final String source;
    private final Stat stat;
    private final Kind kind;
    private final Store store;

    MonitorSignal(String group, String unit, int precision, String source, Stat stat, Kind kind, Store store) {
        this.group = group;
        this.unit = unit;
        this.precision = precision;
        this.source = source;
        this.stat = stat;
        this.kind = kind;
        this.store = store;
    }

    public static Optional<MonitorSignal> of(String key) {
        return Optional.ofNullable(key == null ? null : BY_KEY.get(key));
    }

    /** The 18 keys that have a series (all but RATED_POWER_MVA), in overview order. */
    public static List<MonitorSignal> seriesKeys() {
        return Arrays.stream(values()).filter(MonitorSignal::hasSeries).toList();
    }

    public boolean hasSeries() {
        return store != Store.PASSPORT;
    }

    /** Hourly ML output: buckets of at least one hour on whole UTC hours. */
    public boolean hourly() {
        return store == Store.ML;
    }

    public int cadenceSeconds() {
        return hourly() ? HOUR : MINUTE;
    }

    /** Parameter code in table parameter for MEASUREMENT / THERMAL / ML keys stored in calc_value. */
    public String parameterCode() {
        return name();
    }

    public String group() {
        return group;
    }

    public String unit() {
        return unit;
    }

    public int precision() {
        return precision;
    }

    public String source() {
        return source;
    }

    public Stat stat() {
        return stat;
    }

    public Kind kind() {
        return kind;
    }

    public Store store() {
        return store;
    }
}
