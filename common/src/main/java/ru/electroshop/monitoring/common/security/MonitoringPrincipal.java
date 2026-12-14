package ru.electroshop.monitoring.common.security;

/** Authenticated user taken from the JWT. */
public record MonitoringPrincipal(String login, String role, Integer userId) {
}
