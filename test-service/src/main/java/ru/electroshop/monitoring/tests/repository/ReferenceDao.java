package ru.electroshop.monitoring.tests.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import ru.electroshop.monitoring.tests.dto.Dtos.ConditionParamDto;
import ru.electroshop.monitoring.tests.dto.Dtos.EquipmentDto;
import ru.electroshop.monitoring.tests.dto.Dtos.InstrumentDto;
import ru.electroshop.monitoring.tests.dto.Dtos.NormDto;
import ru.electroshop.monitoring.tests.dto.Dtos.ResultParamDto;
import ru.electroshop.monitoring.tests.dto.Dtos.ScheduleItemDto;
import ru.electroshop.monitoring.tests.dto.Dtos.TestTypeDto;
import ru.electroshop.monitoring.tests.dto.Dtos.UserRef;

import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Read access (JDBC) to reference data: own reference tables (test_type, instrument, ...) and read-only
 * tables of other services (equipment, parameter, test_norm, test_condition, validity_rule, app_user, invalid_reason).
 */
@Repository
public class ReferenceDao {
    private final JdbcTemplate jdbc;

    public ReferenceDao(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record EquipmentRow(Integer id, String code, String name, Integer typeId, String typeCode) {
    }

    public record TestTypeRow(Integer id, String code, String name, String laboratory, boolean requiresSample,
                              String regulationCode, String regulationTitle, String clause) {
    }

    public record ParameterRow(Integer id, String code, String name, String unit, String kind) {
    }

    public record ConditionLimit(String parameterCode, Double min, Double max) {
    }

    /** Joined schedule row with codes. */
    public record ScheduleRow(Integer id, Integer equipmentId, String equipmentCode, String equipmentName,
                              Integer testTypeId, String testTypeCode, String testTypeName, String laboratory,
                              int periodMonths, LocalDate lastDate, LocalDate nextDate, String status) {
        public ScheduleItemDto toDto(LocalDate today) {
            return new ScheduleItemDto(id, equipmentId, equipmentCode, equipmentName, testTypeId, testTypeCode,
                    testTypeName, laboratory, periodMonths, lastDate, nextDate, status,
                    nextDate == null ? null : ChronoUnit.DAYS.between(today, nextDate));
        }
    }

    private static Double dbl(ResultSet rs, String col) throws SQLException {
        Object o = rs.getObject(col);
        return o == null ? null : ((Number) o).doubleValue();
    }

    private static LocalDate date(ResultSet rs, String col) throws SQLException {
        Date d = rs.getDate(col);
        return d == null ? null : d.toLocalDate();
    }

    static Instant instant(ResultSet rs, String col) throws SQLException {
        Timestamp t = rs.getTimestamp(col);
        return t == null ? null : t.toInstant();
    }

    // ---------- equipment ----------

    public List<EquipmentDto> equipment() {
        return jdbc.query("""
                SELECT e.id, e.code, e.name, t.code AS type_code, e.location, e.status
                FROM equipment e JOIN equipment_type t ON t.id = e.type_id ORDER BY e.code""",
                (rs, i) -> new EquipmentDto(rs.getInt("id"), rs.getString("code"), rs.getString("name"),
                        rs.getString("type_code"), rs.getString("location"), rs.getString("status")));
    }

    public Optional<EquipmentRow> equipmentByCode(String code) {
        return jdbc.query("""
                SELECT e.id, e.code, e.name, e.type_id, t.code AS type_code
                FROM equipment e JOIN equipment_type t ON t.id = e.type_id WHERE e.code = ?""",
                (rs, i) -> new EquipmentRow(rs.getInt("id"), rs.getString("code"), rs.getString("name"),
                        rs.getInt("type_id"), rs.getString("type_code")), code).stream().findFirst();
    }

    public Optional<EquipmentRow> equipmentById(Integer id) {
        return jdbc.query("""
                SELECT e.id, e.code, e.name, e.type_id, t.code AS type_code
                FROM equipment e JOIN equipment_type t ON t.id = e.type_id WHERE e.id = ?""",
                (rs, i) -> new EquipmentRow(rs.getInt("id"), rs.getString("code"), rs.getString("name"),
                        rs.getInt("type_id"), rs.getString("type_code")), id).stream().findFirst();
    }

    // ---------- test types ----------

    private static final String TEST_TYPE_SQL = """
            SELECT tt.id, tt.code, tt.name, tt.laboratory, tt.requires_sample, tt.clause,
                   r.code AS reg_code, r.title AS reg_title
            FROM test_type tt LEFT JOIN regulations r ON r.id = tt.regulation_id""";

    private static TestTypeRow testTypeRow(ResultSet rs) throws SQLException {
        return new TestTypeRow(rs.getInt("id"), rs.getString("code"), rs.getString("name"),
                rs.getString("laboratory"), rs.getBoolean("requires_sample"), rs.getString("reg_code"),
                rs.getString("reg_title"), rs.getString("clause"));
    }

    public List<TestTypeRow> testTypeRows() {
        return jdbc.query(TEST_TYPE_SQL + " ORDER BY tt.id", (rs, i) -> testTypeRow(rs));
    }

    public Optional<TestTypeRow> testType(Integer id) {
        return jdbc.query(TEST_TYPE_SQL + " WHERE tt.id = ?", (rs, i) -> testTypeRow(rs), id).stream().findFirst();
    }

    public Optional<TestTypeRow> testTypeByCode(String code) {
        return jdbc.query(TEST_TYPE_SQL + " WHERE tt.code = ?", (rs, i) -> testTypeRow(rs), code).stream().findFirst();
    }

    /** Parameters of a test type (kind test = results, kind condition = conditions). */
    public List<ParameterRow> testTypeParameters(Integer testTypeId) {
        return jdbc.query("""
                SELECT p.id, p.code, p.name, p.unit, p.kind FROM test_type_parameter ttp
                JOIN parameter p ON p.id = ttp.parameter_id WHERE ttp.test_type_id = ? ORDER BY p.id""",
                (rs, i) -> new ParameterRow(rs.getInt("id"), rs.getString("code"), rs.getString("name"),
                        rs.getString("unit"), rs.getString("kind")), testTypeId);
    }

    public Optional<ParameterRow> parameter(String code) {
        return jdbc.query("SELECT id, code, name, unit, kind FROM parameter WHERE code = ?",
                (rs, i) -> new ParameterRow(rs.getInt("id"), rs.getString("code"), rs.getString("name"),
                        rs.getString("unit"), rs.getString("kind")), code).stream().findFirst();
    }

    public List<TestTypeDto> testTypes() {
        List<TestTypeDto> out = new ArrayList<>();
        for (TestTypeRow tt : testTypeRows()) {
            List<ResultParamDto> results = new ArrayList<>();
            List<ConditionParamDto> conditions = new ArrayList<>();
            for (ParameterRow p : testTypeParameters(tt.id())) {
                if ("condition".equals(p.kind())) {
                    List<ConditionParamDto> c = jdbc.query("""
                            SELECT tc.min_value, tc.max_value, r.code AS reg_code, tc.clause FROM test_condition tc
                            LEFT JOIN regulations r ON r.id = tc.regulation_id
                            WHERE tc.test_type_id = ? AND tc.parameter_id = ?""",
                            (rs, i) -> new ConditionParamDto(p.code(), p.name(), p.unit(), dbl(rs, "min_value"),
                                    dbl(rs, "max_value"), rs.getString("reg_code"), rs.getString("clause")),
                            tt.id(), p.id());
                    conditions.add(c.isEmpty()
                            ? new ConditionParamDto(p.code(), p.name(), p.unit(), null, null, null, null) : c.get(0));
                } else {
                    List<NormDto> norms = jdbc.query("""
                            SELECT et.code AS type_code, n.min_value, n.max_value, r.code AS reg_code, n.clause
                            FROM test_norm n JOIN equipment_type et ON et.id = n.type_id
                            LEFT JOIN regulations r ON r.id = n.regulation_id
                            WHERE n.test_type_id = ? AND n.parameter_id = ? ORDER BY et.code""",
                            (rs, i) -> new NormDto(rs.getString("type_code"), dbl(rs, "min_value"),
                                    dbl(rs, "max_value"), rs.getString("reg_code"), rs.getString("clause")),
                            tt.id(), p.id());
                    List<Double[]> unit = jdbc.query(
                            "SELECT min_value, max_value FROM validity_rule WHERE parameter_id = ? ORDER BY id LIMIT 1",
                            (rs, i) -> new Double[]{dbl(rs, "min_value"), dbl(rs, "max_value")}, p.id());
                    NormDto first = norms.isEmpty() ? null : norms.get(0);
                    results.add(new ResultParamDto(p.code(), p.name(), p.unit(),
                            first == null ? null : first.min(), first == null ? null : first.max(), norms,
                            unit.isEmpty() ? null : unit.get(0)[0], unit.isEmpty() ? null : unit.get(0)[1]));
                }
            }
            out.add(new TestTypeDto(tt.id(), tt.code(), tt.name(), tt.laboratory(), tt.requiresSample(),
                    tt.regulationCode(), tt.regulationTitle(), tt.clause(), results, conditions));
        }
        return out;
    }

    /** Allowed condition ranges of a test type. */
    public List<ConditionLimit> conditionLimits(Integer testTypeId) {
        return jdbc.query("""
                SELECT p.code, tc.min_value, tc.max_value FROM test_condition tc
                JOIN parameter p ON p.id = tc.parameter_id WHERE tc.test_type_id = ?""",
                (rs, i) -> new ConditionLimit(rs.getString("code"), dbl(rs, "min_value"), dbl(rs, "max_value")),
                testTypeId);
    }

    /** Norm of a result for test type + equipment type: [min, max] or null. */
    public Double[] norm(Integer testTypeId, Integer equipmentTypeId, Integer parameterId) {
        List<Double[]> l = jdbc.query("""
                SELECT min_value, max_value FROM test_norm WHERE test_type_id = ? AND type_id = ? AND parameter_id = ?""",
                (rs, i) -> new Double[]{dbl(rs, "min_value"), dbl(rs, "max_value")},
                testTypeId, equipmentTypeId, parameterId);
        return l.isEmpty() ? null : l.get(0);
    }

    // ---------- instruments ----------

    public List<InstrumentDto> instruments(LocalDate today) {
        return jdbc.query("SELECT id, name, serial_no, verified_until FROM instrument ORDER BY id",
                (rs, i) -> instrumentDto(rs, today));
    }

    public Optional<InstrumentDto> instrument(Integer id, LocalDate today) {
        if (id == null) {
            return Optional.empty();
        }
        return jdbc.query("SELECT id, name, serial_no, verified_until FROM instrument WHERE id = ?",
                (rs, i) -> instrumentDto(rs, today), id).stream().findFirst();
    }

    private static InstrumentDto instrumentDto(ResultSet rs, LocalDate today) throws SQLException {
        LocalDate until = date(rs, "verified_until");
        return new InstrumentDto(rs.getInt("id"), rs.getString("name"), rs.getString("serial_no"), until,
                until != null && until.isBefore(today));
    }

    // ---------- misc ----------

    public Optional<Integer> equipmentParameterId(Integer equipmentId, Integer parameterId) {
        return jdbc.query("SELECT id FROM equipment_parameter WHERE equipment_id = ? AND parameter_id = ?",
                (rs, i) -> rs.getInt("id"), equipmentId, parameterId).stream().findFirst();
    }

    public Optional<Integer> reasonId(String code) {
        return jdbc.query("SELECT id FROM invalid_reason WHERE code = ?", (rs, i) -> rs.getInt("id"), code)
                .stream().findFirst();
    }

    public Map<Integer, String[]> reasons() {
        Map<Integer, String[]> m = new java.util.HashMap<>();
        jdbc.query("SELECT id, code, name FROM invalid_reason",
                rs -> {
                    m.put(rs.getInt("id"), new String[]{rs.getString("code"), rs.getString("name")});
                });
        return m;
    }

    public UserRef user(Integer id) {
        if (id == null) {
            return null;
        }
        return jdbc.query("SELECT id, login, full_name FROM app_user WHERE id = ?",
                        (rs, i) -> new UserRef(rs.getInt("id"), rs.getString("login"), rs.getString("full_name")), id)
                .stream().findFirst().orElse(new UserRef(id, null, null));
    }

    public Optional<Integer> userIdByLogin(String login) {
        return jdbc.query("SELECT id FROM app_user WHERE login = ?", (rs, i) -> rs.getInt("id"), login)
                .stream().findFirst();
    }

    // ---------- schedule ----------

    private static final String SCHEDULE_SQL = """
            SELECT ett.id, e.id AS equipment_id, e.code AS eq_code, e.name AS eq_name, tt.id AS tt_id,
                   tt.code AS tt_code, tt.name AS tt_name, tt.laboratory, ett.period_months, ett.last_date,
                   ett.next_date, ett.status
            FROM equipment_test_type ett JOIN equipment e ON e.id = ett.equipment_id
            JOIN test_type tt ON tt.id = ett.test_type_id""";

    private static ScheduleRow scheduleRow(ResultSet rs) throws SQLException {
        return new ScheduleRow(rs.getInt("id"), rs.getInt("equipment_id"), rs.getString("eq_code"),
                rs.getString("eq_name"), rs.getInt("tt_id"), rs.getString("tt_code"), rs.getString("tt_name"),
                rs.getString("laboratory"), rs.getInt("period_months"), date(rs, "last_date"),
                date(rs, "next_date"), rs.getString("status"));
    }

    public List<ScheduleRow> schedule() {
        return jdbc.query(SCHEDULE_SQL + " ORDER BY ett.next_date NULLS LAST, e.code, tt.code",
                (rs, i) -> scheduleRow(rs));
    }

    public Optional<ScheduleRow> scheduleRow(Integer id) {
        return jdbc.query(SCHEDULE_SQL + " WHERE ett.id = ?", (rs, i) -> scheduleRow(rs), id).stream().findFirst();
    }

    public void updateScheduleStatus(Integer id, String status) {
        jdbc.update("UPDATE equipment_test_type SET status = ? WHERE id = ?", status, id);
    }

    /** Latest validation result stored by auth-service in audit_log (details JSON), if any. */
    public Optional<String> lastValidationAudit(Integer protocolId, String action) {
        return jdbc.query("""
                SELECT details::text AS d FROM audit_log WHERE object_type = 'protocol' AND object_id = ? AND action = ?
                ORDER BY ts DESC, id DESC LIMIT 1""", (rs, i) -> rs.getString("d"), protocolId.longValue(), action)
                .stream().findFirst();
    }

    public JdbcTemplate jdbc() {
        return jdbc;
    }
}
