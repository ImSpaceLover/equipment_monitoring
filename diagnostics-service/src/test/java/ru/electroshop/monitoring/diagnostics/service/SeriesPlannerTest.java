package ru.electroshop.monitoring.diagnostics.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import ru.electroshop.monitoring.diagnostics.domain.MonitorSignal;
import ru.electroshop.monitoring.diagnostics.dto.MonitorSeriesRequest;
import ru.electroshop.monitoring.diagnostics.dto.MonitorSeriesRequest.Window;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SeriesPlannerTest {
    static final Instant LIMIT = Instant.parse("2026-07-10T09:00:00Z"); // 12:00 MSK

    private static Window w(String id, String compareTo, List<String> keys, String from, String to, Integer step,
                            Integer maxPoints) {
        return new Window(id, compareTo, keys, from, to, step, maxPoints);
    }

    private static SeriesPlanner.Plan plan(Window... windows) {
        return SeriesPlanner.plan(SeriesPlanner.parse(new MonitorSeriesRequest(List.of(windows))), LIMIT);
    }

    private static void fails(String code, String field, Window... windows) {
        assertThatThrownBy(() -> plan(windows)).isInstanceOfSatisfying(MonitorException.class, e -> {
            assertThat(e.code()).isEqualTo(code);
            assertThat(e.field()).isEqualTo(field);
        });
    }

    @ParameterizedTest(name = "{0} s, maxPoints {1} -> {2} s")
    @CsvSource({
            "3600, 240, 60",
            "21600, 240, 300",       // 6 h: 90 s -> 5 min
            "86400, 240, 900",       // 24 h: 360 s -> 15 min
            "86400, 1200, 300",      // expanded 24 h: 72 s -> 5 min
            "604800, 240, 3600",     // 7 days: 2520 s -> 1 h
            "2678400, 240, 14400",   // 31 days: 11160 s -> 4 h
            "2678400, 1200, 3600",   // 31 days expanded: 2232 s -> 1 h
            "86400, 1440, 60",
            "300, 1, 300",
    })
    void smallestSupportedStepWithinMaxPoints(long duration, int maxPoints, int step) {
        assertThat(SeriesPlanner.autoStep(duration, maxPoints)).hasValue(step);
    }

    @Test
    void noStepFitsAVeryLowBudget() {
        assertThat(SeriesPlanner.autoStep(2678400, 10)).isEmpty();
        fails("too_many_points", "windows[0].maxPoints",
                w("A", null, List.of("TOP_OIL"), "2026-06-09T09:00:00Z", "2026-07-10T09:00:00Z", null, 10));
    }

    @Test
    void sixHourMskWindowIsHalfOpenAndMinuteBucketsStartAtFrom() {
        // 06:00-12:00 MSK = [03:00Z, 09:00Z): 360 one-minute buckets, the last starts at 11:59 MSK
        SeriesPlanner.Plan p = plan(w("A", null, List.of("THETA_H"), "2026-07-10T03:00:00Z", "2026-07-10T09:00:00Z",
                60, 1200));
        assertThat(p.windows().get(0).steps()).containsEntry(MonitorSignal.THETA_H, 60);
        assertThat(p.buckets()).isEqualTo(360);
    }

    @Test
    void mlKeysUseWholeHoursAndAtLeastOneHour() {
        SeriesPlanner.Plan p = plan(w("A", null, List.of("THETA_H", "ML_PREDICTED", "E"), "2026-07-10T03:30:00Z",
                "2026-07-10T09:00:00Z", 300, 240));
        assertThat(p.windows().get(0).steps()).containsEntry(MonitorSignal.THETA_H, 300)
                .containsEntry(MonitorSignal.ML_PREDICTED, 3600).containsEntry(MonitorSignal.E, 3600);
        // 03:00 (partial edge) .. 08:00 -> 6 hourly buckets
        assertThat(SeriesPlanner.hourlyBucketCount(Instant.parse("2026-07-10T03:30:00Z"), LIMIT, 3600)).isEqualTo(6);
        assertThat(p.buckets()).isEqualTo(66 + 6 + 6);
        SeriesPlanner.Plan auto = plan(w("A", null, List.of("ML_RESIDUAL_LEVEL"), "2026-06-10T09:00:00Z",
                "2026-07-10T09:00:00Z", null, 240));
        assertThat(auto.windows().get(0).steps()).containsEntry(MonitorSignal.ML_RESIDUAL_LEVEL, 14400);
    }

    @Test
    void comparisonWindowGetsTheSameStepPerKey() {
        SeriesPlanner.Plan p = plan(
                w("A", null, List.of("THETA_H", "E"), "2026-07-10T03:00:00Z", "2026-07-10T09:00:00Z", null, 240),
                w("B", "A", List.of("THETA_H", "E"), "2026-07-09T03:00:00Z", "2026-07-09T09:00:00Z", null, 1200));
        assertThat(p.windows().get(1).steps()).isEqualTo(p.windows().get(0).steps());
        assertThat(p.windows().get(1).steps()).containsEntry(MonitorSignal.THETA_H, 300);
        fails("invalid_window", "windows[1].to",
                w("A", null, List.of("THETA_H"), "2026-07-10T03:00:00Z", "2026-07-10T09:00:00Z", null, 240),
                w("B", "A", List.of("THETA_H"), "2026-07-09T03:00:00Z", "2026-07-09T08:00:00Z", null, 240));
        fails("invalid_window", "windows[0].compareTo",
                w("B", "A", List.of("THETA_H"), "2026-07-09T03:00:00Z", "2026-07-09T09:00:00Z", null, 240),
                w("A", null, List.of("THETA_H"), "2026-07-10T03:00:00Z", "2026-07-10T09:00:00Z", null, 240));
    }

    @Test
    void invalidWindowsAre422WithTheField() {
        fails("invalid_window", "windows[0].to",
                w("A", null, List.of("TOP_OIL"), "2026-07-10T09:00:00Z", "2026-07-10T03:00:00Z", null, null));
        fails("invalid_window", "windows[0].to",
                w("A", null, List.of("TOP_OIL"), "2026-07-10T03:00:00Z", "2026-07-10T03:00:00Z", null, null));
        fails("invalid_window", "windows[0].from",
                w("A", null, List.of("TOP_OIL"), "2026-07-10T03:00:30Z", "2026-07-10T09:00:00Z", null, null));
        fails("invalid_window", "windows[0].to",       // future: after the watermark
                w("A", null, List.of("TOP_OIL"), "2026-07-10T03:00:00Z", "2026-07-10T09:01:00Z", null, null));
        fails("invalid_window", "windows[0].to",       // longer than 31 days
                w("A", null, List.of("TOP_OIL"), "2026-06-01T00:00:00Z", "2026-07-10T00:00:00Z", 86400, null));
        fails("invalid_resolution", "windows[0].stepSeconds",
                w("A", null, List.of("TOP_OIL"), "2026-07-10T03:00:00Z", "2026-07-10T09:00:00Z", 120, null));
        fails("too_many_points", "windows[0].stepSeconds",
                w("A", null, List.of("TOP_OIL"), "2026-07-10T03:00:00Z", "2026-07-10T09:00:00Z", 60, 240));
        fails("invalid_resolution", "windows[0].maxPoints",
                w("A", null, List.of("TOP_OIL"), "2026-07-10T03:00:00Z", "2026-07-10T09:00:00Z", null, 1201));
        assertThatThrownBy(() -> SeriesPlanner.plan(SeriesPlanner.parse(new MonitorSeriesRequest(List.of(
                w("A", null, List.of("TOP_OIL"), "2026-07-10T03:00:00Z", "2026-07-10T09:00:00Z", null, null)))),
                null)).isInstanceOf(MonitorException.class).hasMessageContaining("No data");
    }

    @Test
    void budgetsAreEnforced() {
        List<Window> many = new ArrayList<>();
        for (int i = 0; i < 9; i++) { // 9 x 1200 one-minute buckets = 10 800 > 10 000
            many.add(w("W" + i, null, List.of("THETA_H"), "2026-07-09T13:00:00Z", "2026-07-10T09:00:00Z", 60, 1200));
        }
        fails("too_many_points", "windows", many.toArray(new Window[0]));
        List<Window> pairs = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            pairs.add(w("W" + i, null, MonitorSignal.seriesKeys().stream().map(Enum::name).toList(),
                    "2026-07-10T03:00:00Z", "2026-07-10T09:00:00Z", null, 10));
        }
        fails("too_many_series", "windows", pairs.toArray(new Window[0])); // 54 pairs
        List<Window> windows = new ArrayList<>();
        for (int i = 0; i < 37; i++) {
            windows.add(w("W" + i, null, List.of("THETA_H"), "2026-07-10T03:00:00Z", "2026-07-10T09:00:00Z", null, 10));
        }
        fails("too_many_series", "windows", windows.toArray(new Window[0]));
    }

    @Test
    void malformedRequestsAre400() {
        fails("unknown_key", "windows[0].keys",
                w("A", null, List.of("NOPE"), "2026-07-10T03:00:00Z", "2026-07-10T09:00:00Z", null, null));
        fails("unknown_key", "windows[0].keys", // column-only key has no series
                w("A", null, List.of("RATED_POWER_MVA"), "2026-07-10T03:00:00Z", "2026-07-10T09:00:00Z", null, null));
        fails("malformed_request", "windows[0].from",
                w("A", null, List.of("TOP_OIL"), "10.07.2026 06:00", "2026-07-10T09:00:00Z", null, null));
        fails("invalid_request", "windows[1].id",
                w("A", null, List.of("TOP_OIL"), "2026-07-10T03:00:00Z", "2026-07-10T09:00:00Z", null, null),
                w("A", null, List.of("TOP_OIL"), "2026-07-10T03:00:00Z", "2026-07-10T09:00:00Z", null, null));
        fails("invalid_request", "windows[0].keys",
                w("A", null, List.of("TOP_OIL", "TOP_OIL"), "2026-07-10T03:00:00Z", "2026-07-10T09:00:00Z", null, null));
        assertThatThrownBy(() -> SeriesPlanner.parse(null)).isInstanceOfSatisfying(MonitorException.class,
                e -> assertThat(e.status().value()).isEqualTo(400));
        assertThatThrownBy(() -> SeriesPlanner.parse(new MonitorSeriesRequest(List.of())))
                .isInstanceOfSatisfying(MonitorException.class, e -> assertThat(e.code()).isEqualTo("invalid_request"));
    }
}
