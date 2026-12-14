package ru.electroshop.monitoring.gateway.system;

/**
 * One row of GET /api/admin/system. status UP = the health endpoint answered 2xx within the timeout;
 * responseMs = time to the answer (or to the failure); error = reason of DOWN (null when UP).
 */
public record ServiceStatus(String service, String title, String status, long responseMs, String url, String error) {
    public static final String UP = "UP";
    public static final String DOWN = "DOWN";
}
