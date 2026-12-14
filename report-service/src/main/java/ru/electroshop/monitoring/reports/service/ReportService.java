package ru.electroshop.monitoring.reports.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.electroshop.monitoring.common.kafka.KafkaJson;
import ru.electroshop.monitoring.common.security.MonitoringPrincipal;
import ru.electroshop.monitoring.reports.config.ApiException;
import ru.electroshop.monitoring.reports.dto.ReportDtos.CreateReportRequest;
import ru.electroshop.monitoring.reports.dto.ReportDtos.ReportContent;
import ru.electroshop.monitoring.reports.dto.ReportDtos.ReportSummaryDto;
import ru.electroshop.monitoring.reports.dto.ReportDtos.WorkOrderDto;
import ru.electroshop.monitoring.reports.entity.Report;
import ru.electroshop.monitoring.reports.repository.ReportDataDao;
import ru.electroshop.monitoring.reports.repository.ReportDataDao.Equipment;
import ru.electroshop.monitoring.reports.repository.ReportRepository;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Reports (spec 5.7). The computed content is a snapshot taken at creation and stored as JSON
 * (report.file_path, directory reports.storage-dir); if the file is lost it is recomputed from the stored period.
 */
@Service
public class ReportService {
    private static final Logger log = LoggerFactory.getLogger(ReportService.class);

    private final ReportRepository reports;
    private final ReportDataDao dao;
    private final ReportBuilder builder;
    private final WorkOrderService workOrders;
    private final Audit audit;
    private final Path storage;

    public ReportService(ReportRepository reports, ReportDataDao dao, ReportBuilder builder,
                         WorkOrderService workOrders, Audit audit,
                         @Value("${reports.storage-dir:./data/reports}") String storageDir) {
        this.reports = reports;
        this.dao = dao;
        this.builder = builder;
        this.workOrders = workOrders;
        this.audit = audit;
        this.storage = Path.of(storageDir).toAbsolutePath();
    }

    /** Resolved periods of a report request. */
    public record Periods(LocalDate wallFrom, LocalDate wallTo, LocalDate modelFrom, LocalDate modelTo,
                          boolean lastModelDay) {
    }

    /** lastModelDay (or no dates): model = latest model day in calc_value (today if none), wall = today. */
    public static Periods periods(CreateReportRequest req, LocalDate today, LocalDate latestModelDay) {
        boolean last = req != null && Boolean.TRUE.equals(req.lastModelDay())
                || req == null || (req.periodFrom() == null && req.periodTo() == null);
        if (last) {
            LocalDate m = latestModelDay == null ? today : latestModelDay;
            return new Periods(today, today, m, m, true);
        }
        LocalDate from = req.periodFrom() != null ? req.periodFrom() : req.periodTo();
        LocalDate to = req.periodTo() != null ? req.periodTo() : req.periodFrom();
        if (to.isBefore(from)) {
            throw ApiException.badRequest("periodTo раньше periodFrom");
        }
        return new Periods(from, to, from, to, false);
    }

    @Transactional
    public ReportContent create(CreateReportRequest req, MonitoringPrincipal user) {
        Integer uid = userId(user);
        List<Equipment> equipment = new ArrayList<>();
        if (req == null || req.equipment() == null || req.equipment().isEmpty()) {
            equipment.addAll(dao.equipment());
        } else {
            for (String code : new java.util.LinkedHashSet<>(req.equipment())) {
                equipment.add(dao.equipment(code)
                        .orElseThrow(() -> ApiException.badRequest("неизвестное оборудование " + code)));
            }
        }
        LocalDate today = LocalDate.now();
        Periods p = periods(req, today, dao.latestModelDay().orElse(null));

        Report r = new Report();
        r.setPeriodFrom(p.wallFrom());
        r.setPeriodTo(p.wallTo());
        r.setStatus(Report.DRAFT);
        r.setRevision(1);
        r.setCreatedBy(uid);
        r.setCreatedAt(Instant.now());
        r = reports.saveAndFlush(r);
        for (Equipment e : equipment) {
            dao.addReportEquipment(r.getId(), e.id());
        }
        ReportContent content = builder.build(r.getId(), equipment, p.wallFrom(), p.wallTo(), p.modelFrom(),
                p.modelTo(), p.lastModelDay(), today);
        r.setFilePath(store(r.getId(), content));
        reports.save(r);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("periodFrom", p.wallFrom().toString());
        details.put("periodTo", p.wallTo().toString());
        details.put("modelPeriodFrom", p.modelFrom().toString());
        details.put("modelPeriodTo", p.modelTo().toString());
        details.put("equipment", content.equipment());
        audit.user("REPORT_CREATE", "report", r.getId(), details);
        return withState(r, content);
    }

    private String store(Integer id, ReportContent content) {
        try {
            Files.createDirectories(storage);
            Path f = storage.resolve("report-" + id + ".json");
            Files.writeString(f, KafkaJson.write(content), StandardCharsets.UTF_8);
            return f.toString();
        } catch (Exception e) {
            log.warn("Report snapshot not stored ({}), content will be recomputed on read", e.getMessage());
            return null;
        }
    }

    private ReportContent load(Report r) {
        if (r.getFilePath() != null) {
            try {
                Path f = Path.of(r.getFilePath());
                if (Files.exists(f)) {
                    return KafkaJson.read(Files.readString(f, StandardCharsets.UTF_8), ReportContent.class);
                }
            } catch (Exception e) {
                log.warn("Report snapshot {} not readable: {}", r.getFilePath(), e.getMessage());
            }
        }
        List<Equipment> equipment = dao.reportEquipment(r.getId()).stream()
                .map(c -> dao.equipment(c).orElseThrow()).toList();
        return builder.build(r.getId(), equipment, r.getPeriodFrom(), r.getPeriodTo(), r.getPeriodFrom(),
                r.getPeriodTo(), false, LocalDate.now());
    }

    private ReportContent withState(Report r, ReportContent c) {
        List<WorkOrderDto> wo = workOrders.list(null, null, r.getId());
        return new ReportContent(c.id(), r.getStatus(), r.getRevision(), c.periodFrom(), c.periodTo(),
                c.modelPeriodFrom(), c.modelPeriodTo(), c.lastModelDay(), c.timeBases(), c.generatedAt(),
                c.equipment(), c.summary(), c.warnings(), c.failures(), c.protocols(), c.events(), c.overdueTests(),
                c.recommendations(), wo, dao.user(r.getCreatedBy()), r.getCreatedAt(), dao.user(r.getApprovedBy()),
                r.getApprovedAt());
    }

    public Report find(Integer id) {
        return reports.findById(id).orElseThrow(() -> ApiException.notFound("отчёт " + id + " не найден"));
    }

    @Transactional(readOnly = true)
    public ReportContent content(Integer id) {
        Report r = find(id);
        return withState(r, load(r));
    }

    @Transactional(readOnly = true)
    public List<ReportSummaryDto> list() {
        return reports.findAll().stream()
                .sorted((a, b) -> b.getId().compareTo(a.getId()))
                .map(r -> new ReportSummaryDto(r.getId(), r.getPeriodFrom(), r.getPeriodTo(), r.getStatus(),
                        r.getRevision(), dao.reportEquipment(r.getId()), dao.user(r.getCreatedBy()), r.getCreatedAt(),
                        dao.user(r.getApprovedBy()), r.getApprovedAt(), workOrders.list(null, null, r.getId()).size()))
                .toList();
    }

    @Transactional
    public ReportContent approve(Integer id, MonitoringPrincipal user) {
        Report r = find(id);
        if (Report.APPROVED.equals(r.getStatus())) {
            throw ApiException.conflict("отчёт уже утверждён");
        }
        r.setStatus(Report.APPROVED);
        r.setApprovedBy(userId(user));
        r.setApprovedAt(Instant.now());
        reports.save(r);
        audit.user("REPORT_APPROVE", "report", id, Map.of("status", Report.APPROVED));
        return withState(r, load(r));
    }

    public Integer userId(MonitoringPrincipal user) {
        if (user == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "нет пользователя");
        }
        if (user.userId() != null) {
            return user.userId();
        }
        return dao.userIdByLogin(user.login())
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "неизвестный пользователь"));
    }
}
