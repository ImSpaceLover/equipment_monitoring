package ru.electroshop.monitoring.reports.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.electroshop.monitoring.common.security.MonitoringPrincipal;
import ru.electroshop.monitoring.reports.config.ApiException;
import ru.electroshop.monitoring.reports.dto.ReportDtos.CreateWorkOrderRequest;
import ru.electroshop.monitoring.reports.dto.ReportDtos.ScheduleRow;
import ru.electroshop.monitoring.reports.dto.ReportDtos.WorkOrderDto;
import ru.electroshop.monitoring.reports.entity.WorkOrder;
import ru.electroshop.monitoring.reports.repository.ReportDataDao;
import ru.electroshop.monitoring.reports.repository.ReportDataDao.Equipment;
import ru.electroshop.monitoring.reports.repository.ReportRepository;
import ru.electroshop.monitoring.reports.repository.TestServiceClient;
import ru.electroshop.monitoring.reports.repository.WorkOrderRepository;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Work orders (maintenance / extra_test). extra_test moves next_date of the schedule item via test-service. */
@Service
public class WorkOrderService {
    private static final Logger log = LoggerFactory.getLogger(WorkOrderService.class);
    public static final Set<String> STATUSES = Set.of("issued", "in_progress", "done", "cancelled");

    private final WorkOrderRepository orders;
    private final ReportRepository reports;
    private final ReportDataDao dao;
    private final TestServiceClient testService;
    private final Audit audit;
    private final NamedParameterJdbcTemplate jdbc;

    public WorkOrderService(WorkOrderRepository orders, ReportRepository reports, ReportDataDao dao,
                            TestServiceClient testService, Audit audit, NamedParameterJdbcTemplate jdbc) {
        this.orders = orders;
        this.reports = reports;
        this.dao = dao;
        this.testService = testService;
        this.audit = audit;
        this.jdbc = jdbc;
    }

    @Transactional
    public WorkOrderDto create(Integer reportId, CreateWorkOrderRequest req, Integer userId) {
        if (!reports.existsById(reportId)) {
            throw ApiException.notFound("отчёт " + reportId + " не найден");
        }
        if (req == null || req.equipmentCode() == null) {
            throw ApiException.badRequest("equipmentCode обязателен");
        }
        Equipment eq = dao.equipment(req.equipmentCode())
                .orElseThrow(() -> ApiException.badRequest("неизвестное оборудование " + req.equipmentCode()));
        String kind = req.kind() == null ? WorkOrder.MAINTENANCE : req.kind();
        if (!WorkOrder.MAINTENANCE.equals(kind) && !WorkOrder.EXTRA_TEST.equals(kind)) {
            throw ApiException.badRequest("kind: maintenance или extra_test");
        }
        Integer ettId = null;
        if (WorkOrder.EXTRA_TEST.equals(kind)) {
            ettId = resolveScheduleItem(eq, req);
            if (req.dueDate() == null) {
                throw ApiException.badRequest("для extra_test нужен dueDate (новая дата испытания)");
            }
        }
        String text = req.text() == null || req.text().isBlank() ? defaultText(kind, ettId) : req.text().trim();
        WorkOrder w = new WorkOrder();
        w.setReportId(reportId);
        w.setEquipmentId(eq.id());
        w.setKind(kind);
        w.setEquipmentTestTypeId(ettId);
        w.setText(text);
        w.setDueDate(req.dueDate());
        w.setStatus("issued");
        w.setCreatedBy(userId);
        w.setCreatedAt(Instant.now());
        w = orders.saveAndFlush(w);
        if (ettId != null) {
            try {
                testService.setNextDate(ettId, req.dueDate(), w.getId());
            } catch (Exception e) {
                log.warn("test-service next-date failed: {}", e.getMessage());
                throw new ApiException(HttpStatus.BAD_GATEWAY,
                        "не удалось перенести срок испытания в test-service: " + e.getMessage());
            }
        }
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("reportId", reportId);
        details.put("equipment", eq.code());
        details.put("kind", kind);
        details.put("equipmentTestTypeId", ettId);
        details.put("dueDate", req.dueDate() == null ? null : req.dueDate().toString());
        audit.user("WORK_ORDER_CREATE", "work_order", w.getId(), details);
        return get(w.getId());
    }

    private String defaultText(String kind, Integer ettId) {
        if (ettId != null) {
            return "Внеочередное испытание: " + dao.scheduleItem(ettId).map(ScheduleRow::testTypeName).orElse("");
        }
        return "Техническое обслуживание";
    }

    private Integer resolveScheduleItem(Equipment eq, CreateWorkOrderRequest req) {
        if (req.equipmentTestTypeId() != null) {
            ScheduleRow s = dao.scheduleItem(req.equipmentTestTypeId())
                    .orElseThrow(() -> ApiException.badRequest("нет строки графика " + req.equipmentTestTypeId()));
            if (!eq.code().equals(s.equipmentCode())) {
                throw ApiException.badRequest("строка графика " + s.equipmentTestTypeId() + " относится к "
                        + s.equipmentCode());
            }
            return s.equipmentTestTypeId();
        }
        if (req.testTypeCode() == null) {
            throw ApiException.badRequest("для extra_test нужен equipmentTestTypeId или testTypeCode");
        }
        return dao.schedule(List.of(eq.code())).stream()
                .filter(s -> req.testTypeCode().equals(s.testTypeCode())).findFirst()
                .map(ScheduleRow::equipmentTestTypeId)
                .orElseThrow(() -> ApiException.badRequest("вид испытания " + req.testTypeCode()
                        + " не назначен для " + eq.code()));
    }

    @Transactional
    public WorkOrderDto setStatus(Integer id, String status, MonitoringPrincipal user) {
        if (status == null || !STATUSES.contains(status)) {
            throw ApiException.badRequest("status: issued, in_progress, done, cancelled");
        }
        WorkOrder w = orders.findById(id).orElseThrow(() -> ApiException.notFound("задание " + id + " не найдено"));
        String old = w.getStatus();
        w.setStatus(status);
        orders.saveAndFlush(w);
        audit.user("WORK_ORDER_STATUS", "work_order", id, Map.of("from", old, "to", status));
        return get(id);
    }

    public WorkOrderDto get(Integer id) {
        List<WorkOrderDto> l = query("wo.id = :id", new MapSqlParameterSource("id", id));
        if (l.isEmpty()) {
            throw ApiException.notFound("задание " + id + " не найдено");
        }
        return l.get(0);
    }

    public List<WorkOrderDto> list(String status, String equipmentCode, Integer reportId) {
        StringBuilder where = new StringBuilder("1 = 1");
        MapSqlParameterSource p = new MapSqlParameterSource();
        if (status != null && !status.isBlank()) {
            where.append(" AND wo.status = :status");
            p.addValue("status", status);
        }
        if (equipmentCode != null && !equipmentCode.isBlank()) {
            where.append(" AND e.code = :eq");
            p.addValue("eq", equipmentCode);
        }
        if (reportId != null) {
            where.append(" AND wo.report_id = :rid");
            p.addValue("rid", reportId);
        }
        return query(where.toString(), p);
    }

    private List<WorkOrderDto> query(String where, MapSqlParameterSource p) {
        return jdbc.query("""
                SELECT wo.id, wo.report_id, e.code AS eq, e.name AS eq_name, wo.kind, wo.equipment_test_type_id,
                       tt.code AS tt_code, tt.name AS tt_name, wo.text, wo.due_date, wo.status, wo.created_by, wo.created_at
                FROM work_order wo JOIN equipment e ON e.id = wo.equipment_id
                LEFT JOIN equipment_test_type ett ON ett.id = wo.equipment_test_type_id
                LEFT JOIN test_type tt ON tt.id = ett.test_type_id
                WHERE """ + " " + where + " ORDER BY wo.created_at DESC, wo.id DESC", p,
                (rs, i) -> {
                    Date due = rs.getDate("due_date");
                    Timestamp created = rs.getTimestamp("created_at");
                    return new WorkOrderDto(rs.getInt("id"), (Integer) rs.getObject("report_id"), rs.getString("eq"),
                            rs.getString("eq_name"), rs.getString("kind"), (Integer) rs.getObject("equipment_test_type_id"),
                            rs.getString("tt_code"), rs.getString("tt_name"), rs.getString("text"),
                            due == null ? null : due.toLocalDate(), rs.getString("status"),
                            dao.user(rs.getInt("created_by")), created == null ? null : created.toInstant());
                });
    }
}
