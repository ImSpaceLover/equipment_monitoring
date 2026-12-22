package ru.electroshop.monitoring.diagnostics.dto;

import java.util.List;

/**
 * POST /api/diagnostics/monitor/{equipmentId}/series. from/to are UTC ISO-8601 instants (half-open [from, to)),
 * kept as text so that a malformed value is reported with its field name.
 */
public record MonitorSeriesRequest(List<Window> windows) {

    public record Window(String id, String compareTo, List<String> keys, String from, String to,
                         Integer stepSeconds, Integer maxPoints) {
    }
}
