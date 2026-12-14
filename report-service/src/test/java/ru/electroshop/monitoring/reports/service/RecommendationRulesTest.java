package ru.electroshop.monitoring.reports.service;

import org.junit.jupiter.api.Test;
import ru.electroshop.monitoring.reports.dto.ReportDtos.CreateReportRequest;
import ru.electroshop.monitoring.reports.dto.ReportDtos.Recommendation;
import ru.electroshop.monitoring.reports.dto.ReportDtos.ScheduleRow;
import ru.electroshop.monitoring.reports.dto.ReportDtos.WarningRow;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RecommendationRulesTest {
    static final List<ScheduleRow> SCHEDULE = List.of(
            new ScheduleRow(1, "TSN-1", "INSULATION_RESISTANCE", "Измерение сопротивления изоляции обмоток",
                    LocalDate.of(2026, 12, 21), "due"),
            new ScheduleRow(3, "TSN-1", "OIL_ANALYSIS", "Сокращённый анализ трансформаторного масла",
                    LocalDate.of(2027, 2, 12), "planned"));

    static WarningRow warning(int level, String source, String param) {
        return new WarningRow(1L, "TSN-1", Instant.parse("2026-07-10T12:00:00Z"), level, source, param, param, 117.0,
                116.0, ">=", "active", null, null);
    }

    static List<String> kinds(List<Recommendation> r) {
        return r.stream().map(Recommendation::kind).toList();
    }

    @Test
    void level3GivesExtraTests() {
        List<Recommendation> r = RecommendationRules.build("TSN-1", List.of(warning(3, "rule", "THETA_H")), SCHEDULE, List.of());
        assertEquals(List.of("EXTRA_TEST"), kinds(r));
        assertTrue(r.get(0).text().startsWith("Рекомендуется внеочередное испытание"));
        assertTrue(r.get(0).text().contains("Измерение сопротивления изоляции обмоток"));
    }

    @Test
    void level2GivesNothing() {
        assertEquals(List.of("NONE"), kinds(RecommendationRules.build("TSN-1", List.of(warning(2, "rule", "THETA_H")),
                SCHEDULE, List.of())));
    }

    @Test
    void mlWarningGivesCoolingCheck() {
        List<Recommendation> r = RecommendationRules.build("TSN-1", List.of(warning(1, "ml", "ML_RESIDUAL_LEVEL")),
                SCHEDULE, List.of());
        assertEquals(List.of("COOLING_CHECK"), kinds(r));
        assertTrue(r.get(0).text().toLowerCase().contains("систему охлаждения"));
    }

    @Test
    void overdueTestsAndCombination() {
        List<Recommendation> r = RecommendationRules.build("TSN-1",
                List.of(warning(4, "ml", "ML_RESIDUAL_LEVEL")), SCHEDULE, List.of(SCHEDULE.get(0)));
        assertEquals(List.of("EXTRA_TEST", "COOLING_CHECK", "OVERDUE_TESTS"), kinds(r));
        assertTrue(r.get(2).text().startsWith("Провести просроченные испытания"));
    }

    @Test
    void periodsLastModelDay() {
        LocalDate today = LocalDate.of(2026, 12, 14);
        LocalDate model = LocalDate.of(2026, 7, 12);
        var p = ReportService.periods(new CreateReportRequest(null, null, List.of(), null), today, model);
        assertEquals(today, p.wallFrom());
        assertEquals(model, p.modelFrom());
        assertEquals(model, p.modelTo());
        assertTrue(p.lastModelDay());
        var q = ReportService.periods(new CreateReportRequest(LocalDate.of(2026, 7, 10), LocalDate.of(2026, 7, 11),
                null, false), today, model);
        assertEquals(LocalDate.of(2026, 7, 10), q.modelFrom());
        assertEquals(LocalDate.of(2026, 7, 11), q.wallTo());
        var r = ReportService.periods(new CreateReportRequest(LocalDate.of(2026, 7, 10), LocalDate.of(2026, 7, 11),
                null, true), today, null);
        assertEquals(today, r.modelFrom());
    }
}
