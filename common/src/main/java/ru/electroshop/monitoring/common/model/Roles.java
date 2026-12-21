package ru.electroshop.monitoring.common.model;

/** Codes of rows in table monitoring.role. Spring authorities are "ROLE_" + code. */
public final class Roles {
    public static final String LAB = "LAB";
    public static final String OPERATOR = "OPERATOR";
    public static final String ENGINEER = "ENGINEER";
    public static final String ADMIN = "ADMIN";
    /** Demonstration of scenarios: starts emulator scenarios and watches the TSN cards (V4). */
    public static final String DEMO = "DEMO";

    private Roles() {
    }
}
