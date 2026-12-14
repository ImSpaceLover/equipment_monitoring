package ru.electroshop.monitoring.reports.service;

import ru.electroshop.monitoring.reports.dto.ReportDtos.Recommendation;
import ru.electroshop.monitoring.reports.dto.ReportDtos.ScheduleRow;
import ru.electroshop.monitoring.reports.dto.ReportDtos.WarningRow;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Simple maintenance recommendation rules (spec 5.7), per equipment unit:
 * <ul>
 *   <li>warning level &gt;= 3 -&gt; extra (unscheduled) tests of the unit's test types;</li>
 *   <li>ML warning (deviation from the ML model) -&gt; check the cooling system;</li>
 *   <li>overdue tests -&gt; carry out the overdue tests;</li>
 *   <li>none of the above -&gt; normal operation.</li>
 * </ul>
 */
public final class RecommendationRules {
    public static final int EXTRA_TEST_LEVEL = 3;

    private RecommendationRules() {
    }

    /**
     * @param warnings  warnings of this unit in the period
     * @param schedule  all schedule items of this unit (test types)
     * @param overdue   overdue schedule items of this unit
     */
    public static List<Recommendation> build(String equipmentCode, List<WarningRow> warnings, List<ScheduleRow> schedule,
                                             List<ScheduleRow> overdue) {
        List<Recommendation> out = new ArrayList<>();
        WarningRow worst = warnings.stream().filter(w -> w.level() >= EXTRA_TEST_LEVEL)
                .max((a, b) -> Integer.compare(a.level(), b.level())).orElse(null);
        if (worst != null) {
            Set<String> names = new LinkedHashSet<>();
            schedule.forEach(s -> names.add(s.testTypeName()));
            String tests = names.isEmpty() ? "по программе электроцеха" : String.join("; ", names);
            out.add(new Recommendation(equipmentCode, "EXTRA_TEST",
                    "Рекомендуется внеочередное испытание: " + tests,
                    "предупреждение уровня " + worst.level() + " ("
                            + (worst.parameterName() != null ? worst.parameterName() : worst.parameterCode()) + ")"));
        }
        if (warnings.stream().anyMatch(w -> "ml".equals(w.source()))) {
            int lvl = warnings.stream().filter(w -> "ml".equals(w.source())).mapToInt(WarningRow::level).max().orElse(0);
            out.add(new Recommendation(equipmentCode, "COOLING_CHECK",
                    "Проверить систему охлаждения (вентиляторы дутья, радиаторы, циркуляцию масла)",
                    "отклонение температуры масла от ML-модели, уровень " + lvl));
        }
        if (!overdue.isEmpty()) {
            Set<String> names = new LinkedHashSet<>();
            overdue.forEach(s -> names.add(s.testTypeName() + " (срок " + ReportLayout.d(s.nextDate()) + ")"));
            out.add(new Recommendation(equipmentCode, "OVERDUE_TESTS",
                    "Провести просроченные испытания: " + String.join("; ", names), "срок испытаний истёк"));
        }
        if (out.isEmpty()) {
            out.add(new Recommendation(equipmentCode, "NONE",
                    "Внеочередных мероприятий не требуется, эксплуатация в штатном режиме",
                    "нет предупреждений уровня 3 и выше, отклонений ML-модели и просроченных испытаний"));
        }
        return out;
    }
}
