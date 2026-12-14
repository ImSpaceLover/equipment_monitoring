package ru.electroshop.monitoring.common.model;

/** Codes of rows in table monitoring.parameter created by V3__seed.sql. */
public final class ParameterCodes {
    // measured (OPC UA)
    public static final String I_HV = "I_HV";
    public static final String U_LV = "U_LV";
    public static final String TAP_POS = "TAP_POS";
    public static final String TOP_OIL = "TOP_OIL";
    public static final String AMBIENT = "AMBIENT";
    public static final String FANS_ON = "FANS_ON";
    public static final String EVENT = "EVENT";
    // calculated
    public static final String THETA_H = "THETA_H";
    public static final String THETA_O_CALC = "THETA_O_CALC";
    public static final String V = "V";
    public static final String L = "L";
    public static final String REMAINING_LIFE = "REMAINING_LIFE";
    public static final String REMAINING_LIFE_PCT = "REMAINING_LIFE_PCT";
    public static final String ML_PREDICTED = "ML_PREDICTED";
    public static final String ML_RESIDUAL_LEVEL = "ML_RESIDUAL_LEVEL";
    public static final String ML_EXCEED_HOURS = "ML_EXCEED_HOURS";
    // passport (IEC 60076-7 constants and ratings)
    public static final String RATED_POWER_MVA = "RATED_POWER_MVA";
    public static final String RATED_VOLTAGE_HV_KV = "RATED_VOLTAGE_HV_KV";
    public static final String RATED_VOLTAGE_LV_KV = "RATED_VOLTAGE_LV_KV";
    public static final String RATED_CURRENT_HV = "RATED_CURRENT_HV";
    public static final String COOLING = "COOLING";
    public static final String R = "R";
    public static final String DELTA_THETA_OR = "DELTA_THETA_OR";
    public static final String H_GR = "H_GR";
    public static final String X = "X";
    public static final String Y = "Y";
    public static final String K11 = "K11";
    public static final String K21 = "K21";
    public static final String K22 = "K22";
    public static final String TAU_O = "TAU_O";
    public static final String TAU_W = "TAU_W";
    public static final String DT_MIN = "DT_MIN";
    public static final String REFERENCE_LIFE_H = "REFERENCE_LIFE_H";
    public static final String INITIAL_WEAR_MIN = "INITIAL_WEAR_MIN";
    // test results
    public static final String INSULATION_R = "INSULATION_R";
    public static final String TG_DELTA = "TG_DELTA";
    public static final String OIL_BREAKDOWN_V = "OIL_BREAKDOWN_V";
    public static final String OIL_MOISTURE = "OIL_MOISTURE";
    // test conditions
    public static final String INSULATION_TEMP = "INSULATION_TEMP";
    public static final String AIR_HUMIDITY = "AIR_HUMIDITY";

    private ParameterCodes() {
    }
}
