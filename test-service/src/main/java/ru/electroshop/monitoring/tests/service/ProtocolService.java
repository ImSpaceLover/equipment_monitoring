package ru.electroshop.monitoring.tests.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.electroshop.monitoring.common.kafka.KafkaJson;
import ru.electroshop.monitoring.common.messages.TestResultsMessage;
import ru.electroshop.monitoring.common.model.ReasonCodes;
import ru.electroshop.monitoring.common.security.MonitoringPrincipal;
import ru.electroshop.monitoring.tests.config.ApiException;
import ru.electroshop.monitoring.tests.dto.Dtos.ConditionRow;
import ru.electroshop.monitoring.tests.dto.Dtos.CreateProtocolRequest;
import ru.electroshop.monitoring.tests.dto.Dtos.InstrumentDto;
import ru.electroshop.monitoring.tests.dto.Dtos.Note;
import ru.electroshop.monitoring.tests.dto.Dtos.ProtocolDetailDto;
import ru.electroshop.monitoring.tests.dto.Dtos.ProtocolSummaryDto;
import ru.electroshop.monitoring.tests.dto.Dtos.Remark;
import ru.electroshop.monitoring.tests.dto.Dtos.ResultRow;
import ru.electroshop.monitoring.tests.dto.Dtos.RevisionRef;
import ru.electroshop.monitoring.tests.dto.Dtos.SampleDto;
import ru.electroshop.monitoring.tests.dto.Dtos.SampleInput;
import ru.electroshop.monitoring.tests.dto.Dtos.ValidationRequest;
import ru.electroshop.monitoring.tests.dto.Dtos.ValueInput;
import ru.electroshop.monitoring.tests.entity.EquipmentTestType;
import ru.electroshop.monitoring.tests.entity.Protocol;
import ru.electroshop.monitoring.tests.entity.TestResult;
import ru.electroshop.monitoring.tests.repository.EquipmentTestTypeRepository;
import ru.electroshop.monitoring.tests.repository.KafkaEvents;
import ru.electroshop.monitoring.tests.repository.ProtocolRepository;
import ru.electroshop.monitoring.tests.repository.ReferenceDao;
import ru.electroshop.monitoring.tests.repository.ReferenceDao.ConditionLimit;
import ru.electroshop.monitoring.tests.repository.ReferenceDao.EquipmentRow;
import ru.electroshop.monitoring.tests.repository.ReferenceDao.ParameterRow;
import ru.electroshop.monitoring.tests.repository.ReferenceDao.ScheduleRow;
import ru.electroshop.monitoring.tests.repository.ReferenceDao.TestTypeRow;
import ru.electroshop.monitoring.tests.repository.TestResultRepository;
import ru.electroshop.monitoring.tests.service.ProtocolStateMachine.ValidationRecord;

import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Protocols of tests (spec 5.3): create, validation callback, approve, revise, read.
 *
 * <p>The schema has no table for validation remarks. They are kept (1) in memory, (2) in the audit event
 * PROTOCOL_VALIDATION (details = the full callback body, stored by auth-service in audit_log), read back after a
 * restart, and (3) when neither is available, reconstructed from the invalid test_result rows (reason codes) and
 * re-checkable facts (protocol conditions vs test_condition, instrument.verified_until).
 */
@Service
public class ProtocolService {
    private static final Logger log = LoggerFactory.getLogger(ProtocolService.class);
    public static final String AUDIT_VALIDATION = "PROTOCOL_VALIDATION";

    private final ProtocolRepository protocols;
    private final TestResultRepository results;
    private final EquipmentTestTypeRepository schedule;
    private final ReferenceDao ref;
    private final KafkaEvents events;
    private final Audit audit;
    private final JdbcTemplate jdbc;
    private final int dueSoonDays;
    private final Clock clock;
    private final Map<Integer, ValidationRecord> validations = new ConcurrentHashMap<>();

    public ProtocolService(ProtocolRepository protocols, TestResultRepository results,
                           EquipmentTestTypeRepository schedule, ReferenceDao ref, KafkaEvents events, Audit audit,
                           @Value("${tests.schedule.due-soon-days:14}") int dueSoonDays) {
        this.protocols = protocols;
        this.results = results;
        this.schedule = schedule;
        this.ref = ref;
        this.events = events;
        this.audit = audit;
        this.jdbc = ref.jdbc();
        this.dueSoonDays = dueSoonDays;
        this.clock = Clock.systemDefaultZone();
    }

    private LocalDate today() {
        return LocalDate.now(clock);
    }

    // =====================================================================================
    // create / revise
    // =====================================================================================

    @Transactional
    public ProtocolDetailDto create(CreateProtocolRequest req, MonitoringPrincipal user) {
        if (req == null) {
            throw ApiException.badRequest("пустой запрос");
        }
        EquipmentTestType ett = resolveScheduleItem(req);
        String number = nextNumber(req.testDate() == null ? today() : req.testDate());
        Protocol p = insertProtocol(ett, req, user, number, 1, null, null);
        audit.user("PROTOCOL_CREATE", "protocol", p.getId(), Map.of("number", p.getNumber(), "revision", 1));
        return detail(p.getId());
    }

    @Transactional
    public ProtocolDetailDto revise(Integer id, CreateProtocolRequest req, MonitoringPrincipal user) {
        Protocol prev = find(id);
        ProtocolStateMachine.checkRevisable(prev.getStatus(), protocols.findFirstByPreviousId(id).isPresent());
        if (req == null) {
            throw ApiException.badRequest("пустой запрос");
        }
        EquipmentTestType ett = schedule.findById(prev.getEquipmentTestTypeId()).orElseThrow();
        Protocol p = insertProtocol(ett, req, user, prev.getNumber(), prev.getRevision() + 1, prev.getId(),
                prev.getSampleId());
        audit.user("PROTOCOL_REVISE", "protocol", p.getId(),
                Map.of("number", p.getNumber(), "revision", p.getRevision(), "previousId", prev.getId()));
        return detail(p.getId());
    }

    private EquipmentTestType resolveScheduleItem(CreateProtocolRequest req) {
        if (req.equipmentTestTypeId() != null) {
            return schedule.findById(req.equipmentTestTypeId())
                    .orElseThrow(() -> ApiException.badRequest("нет строки графика " + req.equipmentTestTypeId()));
        }
        if (req.equipmentCode() == null || req.testTypeCode() == null) {
            throw ApiException.badRequest("укажите equipmentTestTypeId или equipmentCode + testTypeCode");
        }
        EquipmentRow e = ref.equipmentByCode(req.equipmentCode())
                .orElseThrow(() -> ApiException.badRequest("неизвестное оборудование " + req.equipmentCode()));
        TestTypeRow tt = ref.testTypeByCode(req.testTypeCode())
                .orElseThrow(() -> ApiException.badRequest("неизвестный вид испытания " + req.testTypeCode()));
        return schedule.findByEquipmentIdAndTestTypeId(e.id(), tt.id())
                .orElseThrow(() -> ApiException.badRequest("вид испытания " + tt.code() + " не назначен для "
                        + e.code()));
    }

    /** Protocol number "П-&lt;year&gt;-&lt;seq&gt;" (seq per year, 4 digits). */
    String nextNumber(LocalDate date) {
        String prefix = "П-" + date.getYear() + "-";
        long n = protocols.countNumbersLike(prefix + "%") + 1;
        String number = prefix + String.format(Locale.ROOT, "%04d", n);
        while (!protocols.findByNumberOrderByRevisionAsc(number).isEmpty()) {
            number = prefix + String.format(Locale.ROOT, "%04d", ++n);
        }
        return number;
    }

    private Protocol insertProtocol(EquipmentTestType ett, CreateProtocolRequest req, MonitoringPrincipal user,
                                    String number, int revision, Integer previousId, Integer inheritedSampleId) {
        Integer uid = userId(user);
        EquipmentRow eq = ref.equipmentById(ett.getEquipmentId()).orElseThrow();
        TestTypeRow tt = ref.testType(ett.getTestTypeId()).orElseThrow();
        Map<String, ParameterRow> params = new LinkedHashMap<>();
        for (ParameterRow p : ref.testTypeParameters(tt.id())) {
            params.put(p.code(), p);
        }
        List<ValueInput> resultsIn = req.results() == null ? List.of() : req.results();
        List<ValueInput> condIn = req.conditions() == null ? List.of() : req.conditions();
        if (resultsIn.isEmpty()) {
            throw ApiException.badRequest("нет результатов испытания");
        }
        checkValues(resultsIn, params, "test", tt.code());
        checkValues(condIn, params, "condition", tt.code());
        if (req.instrumentId() != null && ref.instrument(req.instrumentId(), today()).isEmpty()) {
            throw ApiException.badRequest("неизвестное средство измерений " + req.instrumentId());
        }

        Integer sampleId = inheritedSampleId;
        if (req.sample() != null) {
            if (!tt.requiresSample()) {
                throw ApiException.badRequest("вид испытания " + tt.code() + " не предусматривает образец");
            }
            sampleId = insertSample(ett.getId(), req.sample(), uid, number, revision);
        }

        Protocol p = new Protocol();
        p.setEquipmentTestTypeId(ett.getId());
        p.setSampleId(sampleId);
        p.setInstrumentId(req.instrumentId());
        p.setNumber(number);
        p.setRevision(revision);
        p.setPreviousId(previousId);
        p.setTestDate(req.testDate() == null ? today() : req.testDate());
        p.setStatus(Protocol.DRAFT);
        p.setCreatedBy(uid);
        p.setCreatedAt(Instant.now());
        p = protocols.saveAndFlush(p);

        for (ValueInput v : resultsIn) {
            ParameterRow prm = params.get(v.parameterCode());
            Integer epId = ref.equipmentParameterId(eq.id(), prm.id())
                    .orElseThrow(() -> ApiException.badRequest("параметр " + prm.code() + " не задан для " + eq.code()));
            TestResult r = new TestResult();
            r.setProtocolId(p.getId());
            r.setEquipmentParameterId(epId);
            r.setValueNum(v.value());
            results.save(r);
        }
        results.flush();
        for (ValueInput v : condIn) {
            jdbc.update("INSERT INTO protocol_condition (protocol_id, parameter_id, value) VALUES (?, ?, ?)",
                    p.getId(), params.get(v.parameterCode()).id(), v.value());
        }
        events.publishTestResultsAfterCommit(message(p));
        return p;
    }

    private void checkValues(List<ValueInput> values, Map<String, ParameterRow> params, String kind, String tt) {
        Set<String> seen = new HashSet<>();
        for (ValueInput v : values) {
            if (v == null || v.parameterCode() == null || v.value() == null) {
                throw ApiException.badRequest("нужны parameterCode и value");
            }
            ParameterRow p = params.get(v.parameterCode());
            if (p == null || !kind.equals(p.kind())) {
                throw ApiException.badRequest("параметр " + v.parameterCode() + " не является "
                        + ("test".equals(kind) ? "результатом" : "условием") + " испытания " + tt);
            }
            if (!seen.add(v.parameterCode())) {
                throw ApiException.badRequest("параметр " + v.parameterCode() + " указан дважды");
            }
            if (!Double.isFinite(v.value())) {
                throw ApiException.badRequest("некорректное значение " + v.parameterCode());
            }
        }
    }

    private Integer insertSample(Integer ettId, SampleInput s, Integer uid, String number, int revision) {
        String sampleNo = s.sampleNo() == null || s.sampleNo().isBlank()
                ? "ОБР-" + number + "-" + revision : s.sampleNo().trim();
        Integer exists = jdbc.query("SELECT id FROM sample WHERE sample_no = ?", (rs, i) -> rs.getInt(1), sampleNo)
                .stream().findFirst().orElse(null);
        if (exists != null) {
            throw ApiException.conflict("образец " + sampleNo + " уже зарегистрирован");
        }
        Instant takenAt = s.takenAt() == null ? Instant.now() : s.takenAt();
        GeneratedKeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement(
                    "INSERT INTO sample (equipment_test_type_id, sample_no, taken_at, taken_by, note) VALUES (?, ?, ?, ?, ?)",
                    new String[]{"id"});
            ps.setInt(1, ettId);
            ps.setString(2, sampleNo);
            ps.setTimestamp(3, Timestamp.from(takenAt));
            ps.setObject(4, uid);
            ps.setString(5, s.note());
            return ps;
        }, kh);
        Integer id = Objects.requireNonNull(kh.getKey()).intValue();
        if (s.conditions() != null) {
            Set<String> seen = new HashSet<>();
            for (ValueInput v : s.conditions()) {
                if (v == null || v.parameterCode() == null || v.value() == null || !seen.add(v.parameterCode())) {
                    throw ApiException.badRequest("некорректное условие отбора образца");
                }
                ParameterRow p = ref.parameter(v.parameterCode())
                        .filter(x -> "condition".equals(x.kind()))
                        .orElseThrow(() -> ApiException.badRequest("параметр " + v.parameterCode()
                                + " не является условием"));
                jdbc.update("INSERT INTO sample_condition (sample_id, parameter_id, value) VALUES (?, ?, ?)",
                        id, p.id(), v.value());
            }
        }
        return id;
    }

    private Integer userId(MonitoringPrincipal user) {
        if (user == null) {
            throw new ApiException(org.springframework.http.HttpStatus.UNAUTHORIZED, "нет пользователя");
        }
        if (user.userId() != null) {
            return user.userId();
        }
        return ref.userIdByLogin(user.login())
                .orElseThrow(() -> new ApiException(org.springframework.http.HttpStatus.UNAUTHORIZED,
                        "неизвестный пользователь " + user.login()));
    }

    /** tests.results message built from the stored protocol (units from parameter.unit). */
    TestResultsMessage message(Protocol p) {
        ScheduleRow s = ref.scheduleRow(p.getEquipmentTestTypeId()).orElseThrow();
        List<TestResultsMessage.Result> res = new ArrayList<>();
        for (ResultRow r : resultRows(p, s)) {
            res.add(new TestResultsMessage.Result(r.parameterCode(), r.value(), r.unit()));
        }
        List<TestResultsMessage.Condition> cond = new ArrayList<>();
        for (ConditionRow c : effectiveConditions(p)) {
            cond.add(new TestResultsMessage.Condition(c.parameterCode(), c.value()));
        }
        return new TestResultsMessage(p.getId(), s.equipmentCode(), s.testTypeCode(), res, cond);
    }

    // =====================================================================================
    // validation callback / approve
    // =====================================================================================

    @Transactional
    public ProtocolDetailDto applyValidation(Integer id, ValidationRequest req) {
        Protocol p = find(id);
        ValidationRecord v = new ValidationRecord(req.ok(), req.remarks(), req.notes(), Instant.now());
        validations.put(id, v);
        String before = p.getStatus();
        String after = ProtocolStateMachine.statusAfterValidation(before, v);
        if (!after.equals(before)) {
            p.setStatus(after);
            protocols.save(p);
        }
        if (Protocol.NEEDS_FIX.equals(after) && !v.remarks().isEmpty()) {
            invalidateResults(p, v.remarks());
        }
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("ok", v.ok());
        details.put("remarks", v.remarks());
        details.put("notes", v.notes());
        details.put("status", after);
        audit.system("processing-service", AUDIT_VALIDATION, "protocol", id, details);
        log.info("Protocol {} validation: ok={}, remarks={}, status {} -> {}", id, v.ok(), v.remarks().size(),
                before, after);
        return detail(id);
    }

    private void invalidateResults(Protocol p, List<Remark> remarks) {
        Map<Integer, String[]> reasons = ref.reasons();
        Map<String, Integer> reasonIds = new java.util.HashMap<>();
        reasons.forEach((rid, cn) -> reasonIds.put(cn[0], rid));
        List<Object[]> rows = jdbc.query("""
                SELECT tr.id, p.code FROM test_result tr JOIN equipment_parameter ep ON ep.id = tr.equipment_parameter_id
                JOIN parameter p ON p.id = ep.parameter_id WHERE tr.protocol_id = ?""",
                (rs, i) -> new Object[]{rs.getLong(1), rs.getString(2)}, p.getId());
        Map<String, Long> byCode = new LinkedHashMap<>();
        rows.forEach(r -> byCode.put((String) r[1], (Long) r[0]));
        Map<String, String> inv = ProtocolStateMachine.invalidations(remarks, byCode.keySet());
        inv.forEach((code, reason) -> {
            Integer rid = reasonIds.getOrDefault(reason, reasonIds.get(ReasonCodes.TEST_CONDITIONS));
            jdbc.update("UPDATE test_result SET validity = 'invalid', reason_id = ? WHERE id = ?", rid,
                    byCode.get(code));
        });
    }

    @Transactional
    public ProtocolDetailDto approve(Integer id, MonitoringPrincipal user) {
        Protocol p = find(id);
        ValidationRecord v = validation(p);
        if (v == null && Protocol.DRAFT.equals(p.getStatus())) {
            // the answer of processing-service is missing (e.g. lost): ask for the check again
            events.publishTestResults(message(p));
        }
        ProtocolStateMachine.checkApprovable(p.getStatus(), v);
        Integer uid = userId(user);
        p.setStatus(Protocol.APPROVED);
        p.setApprovedBy(uid);
        p.setApprovedAt(Instant.now());
        protocols.save(p);

        EquipmentTestType ett = schedule.findById(p.getEquipmentTestTypeId()).orElseThrow();
        if (ett.getLastDate() == null || !p.getTestDate().isBefore(ett.getLastDate())) {
            ett.setLastDate(p.getTestDate());
            ett.setNextDate(ScheduleRules.nextDate(p.getTestDate(), ett.getPeriodMonths()));
            ett.setStatus(ScheduleRules.status(ett.getNextDate(), today(), dueSoonDays));
            schedule.save(ett);
        }
        audit.user("PROTOCOL_APPROVE", "protocol", id, Map.of("number", p.getNumber(), "revision", p.getRevision(),
                "nextDate", String.valueOf(ett.getNextDate())));
        return detail(id);
    }

    /** Drops the in-memory validation results (as after a restart). */
    public void clearValidationCache() {
        validations.clear();
    }

    /** Validation of a protocol: memory, then audit_log, then reconstruction from the DB (needs_fix only). */
    ValidationRecord validation(Protocol p) {
        ValidationRecord v = validations.get(p.getId());
        if (v != null) {
            return v;
        }
        try {
            v = ref.lastValidationAudit(p.getId(), AUDIT_VALIDATION).map(json -> {
                ValidationRequest r = KafkaJson.read(json, ValidationRequest.class);
                return new ValidationRecord(r.ok(), r.remarks(), r.notes(), null);
            }).orElse(null);
        } catch (Exception e) {
            log.debug("audit_log not readable: {}", e.getMessage());
        }
        if (v == null && Protocol.NEEDS_FIX.equals(p.getStatus())) {
            v = reconstruct(p);
        }
        if (v != null) {
            validations.put(p.getId(), v);
        }
        return v;
    }

    private ValidationRecord reconstruct(Protocol p) {
        ScheduleRow s = ref.scheduleRow(p.getEquipmentTestTypeId()).orElseThrow();
        List<Remark> remarks = new ArrayList<>();
        Set<String> reasonsSeen = new HashSet<>();
        for (ResultRow r : resultRows(p, s)) {
            if (!"invalid".equals(r.validity()) || r.reasonCode() == null) {
                continue;
            }
            String reason = r.reasonCode();
            if (ReasonCodes.TEST_CONDITIONS.equals(reason) || ReasonCodes.INSTRUMENT_VERIFICATION.equals(reason)) {
                if (!reasonsSeen.add(reason)) {
                    continue;
                }
                if (ReasonCodes.TEST_CONDITIONS.equals(reason)) {
                    int before = remarks.size();
                    for (ConditionRow c : conditionRows(p)) {
                        if (Boolean.FALSE.equals(c.ok())) {
                            remarks.add(new Remark(c.parameterCode(), reason, conditionMessage(c)));
                        }
                    }
                    if (remarks.size() == before) {
                        remarks.add(new Remark(null, reason, r.reasonName()));
                    }
                } else {
                    InstrumentDto ins = ref.instrument(p.getInstrumentId(), today()).orElse(null);
                    remarks.add(new Remark(null, reason, ins == null ? r.reasonName()
                            : "Просрочена поверка средства измерений " + ins.name() + " (до " + ins.verifiedUntil() + ")"));
                }
            } else {
                remarks.add(new Remark(r.parameterCode(), reason,
                        r.name() + " = " + fmt(r.value()) + ": " + r.reasonName()));
            }
        }
        return new ValidationRecord(false, remarks, normNotes(p, s), null);
    }

    static String conditionMessage(ConditionRow c) {
        StringBuilder sb = new StringBuilder();
        sb.append(c.name()).append(" = ").append(fmt(c.value())).append(c.unit() == null ? "" : " " + c.unit())
                .append(" вне допустимых условий испытания (");
        if (c.min() != null) {
            sb.append("не ниже ").append(fmt(c.min()));
        }
        if (c.max() != null) {
            sb.append(c.min() != null ? ", " : "").append("не выше ").append(fmt(c.max()));
        }
        return sb.append(")").toString();
    }

    private List<Note> normNotes(Protocol p, ScheduleRow s) {
        List<Note> notes = new ArrayList<>();
        for (ResultRow r : resultRows(p, s)) {
            if (Boolean.FALSE.equals(r.inNorm())) {
                notes.add(new Note(r.parameterCode(), r.name() + " = " + fmt(r.value()) + " вне нормы"));
            }
        }
        return notes;
    }

    static String fmt(Double v) {
        if (v == null) {
            return "-";
        }
        if (v == Math.rint(v) && Math.abs(v) < 1e12) {
            return String.valueOf(v.longValue());
        }
        return String.format(Locale.ROOT, "%.4g", v).replaceAll("0+$", "").replaceAll("\\.$", "");
    }

    // =====================================================================================
    // read
    // =====================================================================================

    public Protocol find(Integer id) {
        return protocols.findById(id).orElseThrow(() -> ApiException.notFound("протокол " + id + " не найден"));
    }

    @Transactional(readOnly = true)
    public List<ProtocolSummaryDto> list(String status, String equipmentCode) {
        StringBuilder sql = new StringBuilder("""
                SELECT p.id FROM protocol p JOIN equipment_test_type ett ON ett.id = p.equipment_test_type_id
                JOIN equipment e ON e.id = ett.equipment_id WHERE 1 = 1""");
        List<Object> args = new ArrayList<>();
        if (status != null && !status.isBlank()) {
            sql.append(" AND p.status = ?");
            args.add(status);
        }
        if (equipmentCode != null && !equipmentCode.isBlank()) {
            sql.append(" AND e.code = ?");
            args.add(equipmentCode);
        }
        sql.append(" ORDER BY p.created_at DESC, p.id DESC");
        List<Integer> ids = jdbc.query(sql.toString(), (rs, i) -> rs.getInt(1), args.toArray());
        List<ProtocolSummaryDto> out = new ArrayList<>();
        for (Protocol p : protocols.findAllById(ids)) {
            ScheduleRow s = ref.scheduleRow(p.getEquipmentTestTypeId()).orElseThrow();
            out.add(new ProtocolSummaryDto(p.getId(), p.getNumber(), p.getRevision(), p.getPreviousId(),
                    p.getEquipmentTestTypeId(), s.equipmentCode(), s.equipmentName(), s.testTypeCode(),
                    s.testTypeName(), p.getTestDate(), p.getStatus(),
                    ProtocolStateMachine.validationState(p.getStatus(), validation(p)),
                    ref.user(p.getCreatedBy()), p.getCreatedAt(), ref.user(p.getApprovedBy()), p.getApprovedAt()));
        }
        out.sort((a, b) -> Integer.compare(ids.indexOf(a.id()), ids.indexOf(b.id())));
        return out;
    }

    @Transactional(readOnly = true)
    public ProtocolDetailDto detail(Integer id) {
        Protocol p = find(id);
        ScheduleRow s = ref.scheduleRow(p.getEquipmentTestTypeId()).orElseThrow();
        TestTypeRow tt = ref.testType(s.testTypeId()).orElseThrow();
        ValidationRecord v = validation(p);
        List<Remark> remarks = v == null ? List.of() : v.remarks();
        List<Note> notes = v == null || v.notes().isEmpty() ? normNotes(p, s) : v.notes();
        List<RevisionRef> revisions = protocols.findByNumberOrderByRevisionAsc(p.getNumber()).stream()
                .map(x -> new RevisionRef(x.getId(), x.getRevision(), x.getStatus(), x.getTestDate(), x.getCreatedAt()))
                .toList();
        Integer nextRevisionId = protocols.findFirstByPreviousId(p.getId()).map(Protocol::getId).orElse(null);
        return new ProtocolDetailDto(p.getId(), p.getNumber(), p.getRevision(), p.getPreviousId(), nextRevisionId,
                p.getEquipmentTestTypeId(), s.equipmentCode(), s.equipmentName(), s.testTypeCode(), s.testTypeName(),
                tt.laboratory(), tt.regulationCode(), tt.regulationTitle(), tt.clause(), p.getTestDate(),
                p.getStatus(), ProtocolStateMachine.validationState(p.getStatus(), v),
                ref.instrument(p.getInstrumentId(), p.getTestDate()).orElse(null), sample(p.getSampleId()),
                resultRows(p, s), conditionRows(p), remarks, notes, revisions,
                ref.user(p.getCreatedBy()), p.getCreatedAt(), ref.user(p.getApprovedBy()), p.getApprovedAt());
    }

    private List<ResultRow> resultRows(Protocol p, ScheduleRow s) {
        Integer typeId = ref.equipmentById(s.equipmentId()).map(EquipmentRow::typeId).orElse(null);
        Map<Integer, String[]> reasons = ref.reasons();
        return jdbc.query("""
                SELECT tr.value_num, tr.validity, tr.reason_id, p.id AS pid, p.code, p.name, p.unit
                FROM test_result tr JOIN equipment_parameter ep ON ep.id = tr.equipment_parameter_id
                JOIN parameter p ON p.id = ep.parameter_id WHERE tr.protocol_id = ? ORDER BY tr.id""",
                (rs, i) -> {
                    Object o = rs.getObject("value_num");
                    Double value = o == null ? null : ((Number) o).doubleValue();
                    Object rid = rs.getObject("reason_id");
                    String[] reason = rid == null ? null : reasons.get(((Number) rid).intValue());
                    Double[] norm = ref.norm(s.testTypeId(), typeId, rs.getInt("pid"));
                    Double min = norm == null ? null : norm[0];
                    Double max = norm == null ? null : norm[1];
                    Boolean inNorm = norm == null || value == null ? null
                            : (min == null || value >= min) && (max == null || value <= max);
                    return new ResultRow(rs.getString("code"), rs.getString("name"), rs.getString("unit"), value,
                            rs.getString("validity"), reason == null ? null : reason[0],
                            reason == null ? null : reason[1], min, max, inNorm);
                }, p.getId());
    }

    /** Conditions of the protocol with allowed ranges. */
    private List<ConditionRow> conditionRows(Protocol p) {
        Map<String, ConditionLimit> limits = new java.util.HashMap<>();
        ScheduleRow s = ref.scheduleRow(p.getEquipmentTestTypeId()).orElseThrow();
        ref.conditionLimits(s.testTypeId()).forEach(l -> limits.put(l.parameterCode(), l));
        return jdbc.query("""
                SELECT p.code, p.name, p.unit, pc.value FROM protocol_condition pc
                JOIN parameter p ON p.id = pc.parameter_id WHERE pc.protocol_id = ? ORDER BY p.id""",
                (rs, i) -> conditionRow(rs.getString("code"), rs.getString("name"), rs.getString("unit"),
                        rs.getDouble("value"), limits.get(rs.getString("code"))), p.getId());
    }

    /** Protocol conditions plus sample conditions not given for the protocol (sent to processing). */
    private List<ConditionRow> effectiveConditions(Protocol p) {
        List<ConditionRow> out = new ArrayList<>(conditionRows(p));
        SampleDto s = sample(p.getSampleId());
        if (s != null) {
            Set<String> have = new HashSet<>();
            out.forEach(c -> have.add(c.parameterCode()));
            s.conditions().stream().filter(c -> !have.contains(c.parameterCode())).forEach(out::add);
        }
        return out;
    }

    private static ConditionRow conditionRow(String code, String name, String unit, double value, ConditionLimit l) {
        Double min = l == null ? null : l.min();
        Double max = l == null ? null : l.max();
        Boolean ok = l == null ? null : (min == null || value >= min) && (max == null || value <= max);
        return new ConditionRow(code, name, unit, value, min, max, ok);
    }

    private SampleDto sample(Integer sampleId) {
        if (sampleId == null) {
            return null;
        }
        return jdbc.query("SELECT id, equipment_test_type_id, sample_no, taken_at, taken_by, note FROM sample WHERE id = ?",
                (rs, i) -> {
                    Integer ettId = rs.getInt("equipment_test_type_id");
                    Map<String, ConditionLimit> limits = new java.util.HashMap<>();
                    ref.scheduleRow(ettId).ifPresent(s -> ref.conditionLimits(s.testTypeId())
                            .forEach(l -> limits.put(l.parameterCode(), l)));
                    List<ConditionRow> cond = jdbc.query("""
                            SELECT p.code, p.name, p.unit, sc.value FROM sample_condition sc
                            JOIN parameter p ON p.id = sc.parameter_id WHERE sc.sample_id = ? ORDER BY p.id""",
                            (r2, j) -> conditionRow(r2.getString("code"), r2.getString("name"), r2.getString("unit"),
                                    r2.getDouble("value"), limits.get(r2.getString("code"))), sampleId);
                    Object takenBy = rs.getObject("taken_by");
                    Timestamp ts = rs.getTimestamp("taken_at");
                    return new SampleDto(rs.getInt("id"), rs.getString("sample_no"), ts == null ? null : ts.toInstant(),
                            takenBy == null ? null : ref.user(((Number) takenBy).intValue()), rs.getString("note"), cond);
                }, sampleId).stream().findFirst().orElse(null);
    }
}
