package ru.electroshop.monitoring.common.model;

import java.util.regex.Pattern;

/**
 * Display form of equipment codes in generated documents: the code prefix TSN is shown as Cyrillic «ТСН»
 * (TSN-1 -> ТСН-1). Codes stay unchanged in the database, Kafka and the REST APIs.
 */
public final class EquipmentNames {
    private static final String LATIN = "TSN";
    private static final String CYRILLIC = "ТСН";
    /** A code TSN-n not inside a longer word; OPC UA addresses such as s=TSN1.TopOil are left as they are. */
    private static final Pattern IN_TEXT = Pattern.compile("(?<![A-Za-z0-9_.])TSN(?=-\\d)");

    private EquipmentNames() {
    }

    /** "TSN-1" -> "ТСН-1"; other codes unchanged; null -> null. */
    public static String display(String code) {
        if (code == null) {
            return null;
        }
        return code.startsWith(LATIN) ? CYRILLIC + code.substring(LATIN.length()) : code;
    }

    /** Replaces every equipment code TSN-n inside a free text (failure descriptions etc.). */
    public static String displayText(String text) {
        return text == null ? null : IN_TEXT.matcher(text).replaceAll(CYRILLIC);
    }
}
