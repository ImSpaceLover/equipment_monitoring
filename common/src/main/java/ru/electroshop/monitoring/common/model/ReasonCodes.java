package ru.electroshop.monitoring.common.model;

/** Codes of rows in table monitoring.invalid_reason. */
public final class ReasonCodes {
    public static final String RANGE = "RANGE";
    public static final String RATE = "RATE";
    public static final String STUCK = "STUCK";
    public static final String INCONSISTENT = "INCONSISTENT";
    public static final String OPC_STATUS = "OPC_STATUS";
    public static final String NO_VALID_DATA = "NO_VALID_DATA";
    public static final String TEST_CONDITIONS = "TEST_CONDITIONS";
    public static final String INSTRUMENT_VERIFICATION = "INSTRUMENT_VERIFICATION";
    public static final String UNIT_RANGE = "UNIT_RANGE";

    private ReasonCodes() {
    }
}
