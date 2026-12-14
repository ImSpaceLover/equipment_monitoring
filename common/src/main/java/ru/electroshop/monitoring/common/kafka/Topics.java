package ru.electroshop.monitoring.common.kafka;

/** Kafka topic names (section 8 of the spec). Message key is always the equipment code, e.g. "TSN-1". */
public final class Topics {
    public static final String TELEMETRY_RAW = "telemetry.raw";
    public static final String TELEMETRY_VALID = "telemetry.valid";
    public static final String TESTS_RESULTS = "tests.results";
    public static final String THERMAL_CALC = "thermal.calc";
    public static final String ML_RESIDUAL = "ml.residual";
    public static final String ALERTS = "alerts";
    public static final String SYSTEM_HEALTH = "system.health";
    public static final String NOTIFICATIONS = "notifications";
    public static final String AUDIT = "audit";

    private Topics() {
    }
}
