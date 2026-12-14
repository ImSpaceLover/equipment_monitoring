package ru.electroshop.monitoring.common.model;

/** Codes of rows in table monitoring.role. Spring authorities are "ROLE_" + code. */
public final class Roles {
    public static final String LAB = "LAB";
    public static final String OPERATOR = "OPERATOR";
    public static final String ENGINEER = "ENGINEER";
    public static final String ADMIN = "ADMIN";

    private Roles() {
    }
}
