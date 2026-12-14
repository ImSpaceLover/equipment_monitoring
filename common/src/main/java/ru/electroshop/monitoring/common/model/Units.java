package ru.electroshop.monitoring.common.model;

import java.util.Map;

/** Russian display form of the units stored in table parameter.unit (degC -> °C, MOhm -> МОм ...). */
public final class Units {
    private static final Map<String, String> RU = Map.of(
            "degC", "°C", "MOhm", "МОм", "kV", "кВ", "A", "А", "MVA", "МВ·А", "K", "К", "h", "ч", "min", "мин",
            "g/t", "г/т");

    private Units() {
    }

    /** Unknown units are returned unchanged; null -> null. */
    public static String display(String unit) {
        return unit == null ? null : RU.getOrDefault(unit, unit);
    }
}
