package ru.electroshop.monitoring.reports.service;

import org.springframework.stereotype.Component;
import ru.electroshop.monitoring.common.model.ParameterCodes;
import ru.electroshop.monitoring.reports.dto.ReportDtos.EventRow;
import ru.electroshop.monitoring.reports.dto.ReportDtos.FailureRow;
import ru.electroshop.monitoring.reports.dto.ReportDtos.ProtocolRow;
import ru.electroshop.monitoring.reports.dto.ReportDtos.Recommendation;
import ru.electroshop.monitoring.reports.dto.ReportDtos.ReportContent;
import ru.electroshop.monitoring.reports.dto.ReportDtos.ScheduleRow;
import ru.electroshop.monitoring.reports.dto.ReportDtos.SummaryRow;
import ru.electroshop.monitoring.reports.dto.ReportDtos.TimeBase;
import ru.electroshop.monitoring.reports.dto.ReportDtos.WarningRow;
import ru.electroshop.monitoring.reports.repository.ReportDataDao;
import ru.electroshop.monitoring.reports.repository.ReportDataDao.CalcPoint;
import ru.electroshop.monitoring.reports.repository.ReportDataDao.Equipment;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Computes the content of a report from the database (read-only on tables of other services).
 * Model time (emulator clock): THETA_H/L/remaining life (calc_value), warnings, events.
 * Wall time: system failures, protocols, schedule (overdue tests), work orders.
 */
@Component
public class ReportBuilder {
    public static final String MODEL = "model";
    public static final String WALL = "wall";

    private final ReportDataDao dao;

    public ReportBuilder(ReportDataDao dao) {
        this.dao = dao;
    }

    static Instant start(LocalDate d) {
        return d.atStartOfDay().toInstant(ZoneOffset.UTC);
    }

    public ReportContent build(Integer id, List<Equipment> equipment, LocalDate wallFrom, LocalDate wallTo,
                               LocalDate modelFrom, LocalDate modelTo, boolean lastModelDay, LocalDate today) {
        List<String> codes = equipment.stream().map(Equipment::code).toList();
        Instant mFrom = start(modelFrom);
        Instant mTo = start(modelTo.plusDays(1));
        Instant wFrom = start(wallFrom);
        Instant wTo = start(wallTo.plusDays(1));

        List<WarningRow> warnings = codes.isEmpty() ? List.of() : dao.warnings(codes, mFrom, mTo);
        List<FailureRow> failures = codes.isEmpty() ? List.of() : dao.failures(codes, wFrom, wTo);
        List<ProtocolRow> protocols = codes.isEmpty() ? List.of() : dao.protocols(codes, wallFrom, wallTo);
        List<EventRow> events = codes.isEmpty() ? List.of() : dao.events(codes, mFrom, mTo);
        List<ScheduleRow> schedule = codes.isEmpty() ? List.of() : dao.schedule(codes);
        List<ScheduleRow> overdue = schedule.stream()
                .filter(s -> "overdue".equals(s.status()) || (s.nextDate() != null && s.nextDate().isBefore(today)))
                .toList();

        List<SummaryRow> summary = new ArrayList<>();
        List<Recommendation> recs = new ArrayList<>();
        for (Equipment e : equipment) {
            Optional<CalcPoint> max = dao.calc(e.code(), ParameterCodes.THETA_H, mFrom, mTo, "cv.value DESC");
            Optional<CalcPoint> l0 = dao.calc(e.code(), ParameterCodes.L, mFrom, mTo, "cv.ts ASC");
            Optional<CalcPoint> l1 = dao.calc(e.code(), ParameterCodes.L, mFrom, mTo, "cv.ts DESC");
            Optional<CalcPoint> rl = dao.latestBefore(e.code(), ParameterCodes.REMAINING_LIFE, mTo);
            Optional<CalcPoint> rlp = dao.latestBefore(e.code(), ParameterCodes.REMAINING_LIFE_PCT, mTo);
            List<WarningRow> ew = warnings.stream().filter(w -> e.code().equals(w.equipmentCode())).toList();
            Double wear = l0.isPresent() && l1.isPresent() ? l1.get().value() - l0.get().value() : null;
            summary.add(new SummaryRow(e.code(), e.name(), max.map(CalcPoint::value).orElse(null),
                    max.map(CalcPoint::ts).orElse(null), wear, l0.map(CalcPoint::value).orElse(null),
                    l1.map(CalcPoint::value).orElse(null), rl.map(CalcPoint::value).orElse(null),
                    rlp.map(CalcPoint::value).orElse(null), ew.size(),
                    ew.stream().mapToInt(WarningRow::level).max().orElse(0),
                    (int) events.stream().filter(x -> e.code().equals(x.equipmentCode())).count(),
                    (int) failures.stream().filter(x -> e.code().equals(x.equipmentCode())).count()));
            recs.addAll(RecommendationRules.build(e.code(), ew,
                    schedule.stream().filter(s -> e.code().equals(s.equipmentCode())).toList(),
                    overdue.stream().filter(s -> e.code().equals(s.equipmentCode())).toList()));
        }

        List<TimeBase> bases = List.of(
                new TimeBase("summary", MODEL, modelFrom, modelTo),
                new TimeBase("warnings", MODEL, modelFrom, modelTo),
                new TimeBase("events", MODEL, modelFrom, modelTo),
                new TimeBase("failures", WALL, wallFrom, wallTo),
                new TimeBase("protocols", WALL, wallFrom, wallTo),
                new TimeBase("overdueTests", WALL, today, today));
        return new ReportContent(id, "draft", 1, wallFrom, wallTo, modelFrom, modelTo, lastModelDay, bases,
                Instant.now(), codes, summary, warnings, failures, protocols, events, overdue, recs, List.of(),
                null, null, null, null);
    }
}
