package ru.electroshop.monitoring.processing.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import ru.electroshop.monitoring.processing.dto.EventDto;
import ru.electroshop.monitoring.processing.dto.InvalidReasonDto;
import ru.electroshop.monitoring.processing.dto.MeasurementDto;
import ru.electroshop.monitoring.processing.dto.TestConditionDto;
import ru.electroshop.monitoring.processing.dto.TestNormDto;
import ru.electroshop.monitoring.processing.dto.ValidityRuleDto;
import ru.electroshop.monitoring.processing.service.TestValidator;
import ru.electroshop.monitoring.processing.service.ValidityChecker;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Plain SQL reads of processing (reference data, test data of test-service, REST read models). */
@Repository
public class ProcessingQueries {
    private final JdbcTemplate jdbc;

    public ProcessingQueries(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ---------------- reference data ----------------

    public record ChannelRef(int channelId, int equipmentDbId, String equipmentCode, int typeId, String parameterCode) {
    }

    public record EquipmentRef(int id, String code, int typeId) {
    }

    public List<ChannelRef> channels() {
        return jdbc.query("""
                SELECT c.id, e.id AS eq_id, e.code, e.type_id, p.code AS p_code
                FROM monitoring.channel c
                JOIN monitoring.equipment_parameter ep ON ep.id = c.equipment_parameter_id
                JOIN monitoring.equipment e ON e.id = ep.equipment_id
                JOIN monitoring.parameter p ON p.id = ep.parameter_id""",
                (rs, i) -> new ChannelRef(rs.getInt("id"), rs.getInt("eq_id"), rs.getString("code"),
                        rs.getInt("type_id"), rs.getString("p_code")));
    }

    public List<EquipmentRef> equipment() {
        return jdbc.query("SELECT id, code, type_id FROM monitoring.equipment",
                (rs, i) -> new EquipmentRef(rs.getInt("id"), rs.getString("code"), rs.getInt("type_id")));
    }

    /** Validity rules keyed by "typeId:parameterCode". */
    public Map<String, ValidityChecker.Rule> validityRules() {
        Map<String, ValidityChecker.Rule> m = new HashMap<>();
        jdbc.query("""
                SELECT vr.type_id, p.code, vr.min_value, vr.max_value, vr.max_rate_per_min, vr.stuck_hours
                FROM monitoring.validity_rule vr JOIN monitoring.parameter p ON p.id = vr.parameter_id
                ORDER BY vr.id""", rs -> {
            m.put(rs.getInt("type_id") + ":" + rs.getString("code"), new ValidityChecker.Rule(
                    dbl(rs, "min_value"), dbl(rs, "max_value"), dbl(rs, "max_rate_per_min"), dbl(rs, "stuck_hours")));
        });
        return m;
    }

    public Map<String, Integer> codeIds(String table) {
        if (!"invalid_reason".equals(table) && !"event_type".equals(table)) {
            throw new IllegalArgumentException(table);
        }
        Map<String, Integer> m = new HashMap<>();
        jdbc.query("SELECT id, code FROM monitoring." + table, rs -> {
            m.put(rs.getString("code"), rs.getInt("id"));
        });
        return m;
    }

    // ---------------- test validation ----------------

    private static TestValidator.Limit limit(ResultSet rs) throws SQLException {
        return new TestValidator.Limit(rs.getString("code"), rs.getString("name"), rs.getString("unit"),
                dbl(rs, "min_value"), dbl(rs, "max_value"), rs.getString("reg"), rs.getString("clause"));
    }

    public List<TestValidator.Limit> testConditions(String testTypeCode) {
        return jdbc.query("""
                SELECT p.code, p.name, p.unit, tc.min_value, tc.max_value, r.code AS reg, tc.clause
                FROM monitoring.test_condition tc
                JOIN monitoring.test_type tt ON tt.id = tc.test_type_id
                JOIN monitoring.parameter p ON p.id = tc.parameter_id
                LEFT JOIN monitoring.regulations r ON r.id = tc.regulation_id
                WHERE tt.code = ? ORDER BY tc.id""", (rs, i) -> limit(rs), testTypeCode);
    }

    /** Admissible unit ranges (validity_rule) of the equipment type, keyed by parameter code. */
    public Map<String, TestValidator.Limit> unitRanges(String equipmentCode) {
        Map<String, TestValidator.Limit> m = new HashMap<>();
        jdbc.query("""
                SELECT p.code, p.name, p.unit, vr.min_value, vr.max_value, r.code AS reg, vr.clause
                FROM monitoring.validity_rule vr
                JOIN monitoring.equipment e ON e.type_id = vr.type_id
                JOIN monitoring.parameter p ON p.id = vr.parameter_id
                LEFT JOIN monitoring.regulations r ON r.id = vr.regulation_id
                WHERE e.code = ?""", rs -> {
            TestValidator.Limit l = limit(rs);
            m.put(l.parameterCode(), l);
        }, equipmentCode);
        return m;
    }

    public List<TestValidator.Limit> testNorms(String testTypeCode, String equipmentCode) {
        return jdbc.query("""
                SELECT p.code, p.name, p.unit, n.min_value, n.max_value, r.code AS reg, n.clause
                FROM monitoring.test_norm n
                JOIN monitoring.test_type tt ON tt.id = n.test_type_id
                JOIN monitoring.equipment e ON e.type_id = n.type_id
                JOIN monitoring.parameter p ON p.id = n.parameter_id
                LEFT JOIN monitoring.regulations r ON r.id = n.regulation_id
                WHERE tt.code = ? AND e.code = ? ORDER BY n.id""", (rs, i) -> limit(rs), testTypeCode, equipmentCode);
    }

    /** Protocol row with its instrument: empty if the protocol does not exist (yet). */
    public Optional<Optional<TestValidator.Instrument>> protocolInstrument(int protocolId) {
        List<Optional<TestValidator.Instrument>> l = jdbc.query("""
                SELECT pr.test_date, i.name, i.serial_no, i.verified_until
                FROM monitoring.protocol pr LEFT JOIN monitoring.instrument i ON i.id = pr.instrument_id
                WHERE pr.id = ?""", (rs, n) -> rs.getString("name") == null ? Optional.empty()
                : Optional.of(new TestValidator.Instrument(rs.getString("name"), rs.getString("serial_no"),
                rs.getObject("verified_until", LocalDate.class), rs.getObject("test_date", LocalDate.class))),
                protocolId);
        return l.isEmpty() ? Optional.empty() : Optional.of(l.getFirst());
    }

    // ---------------- REST read models ----------------

    public List<MeasurementDto> measurements(String equipmentId, String parameterCode, Integer channelId,
                                             Instant from, Instant to, int limit) {
        StringBuilder sql = new StringBuilder("""
                SELECT m.channel_id, e.code AS eq, p.code AS pc, m.ts, m.value, m.validity, r.code AS rc, r.name AS rn
                FROM monitoring.measurement m
                JOIN monitoring.channel c ON c.id = m.channel_id
                JOIN monitoring.equipment_parameter ep ON ep.id = c.equipment_parameter_id
                JOIN monitoring.equipment e ON e.id = ep.equipment_id
                JOIN monitoring.parameter p ON p.id = ep.parameter_id
                LEFT JOIN monitoring.invalid_reason r ON r.id = m.reason_id
                WHERE 1 = 1""");
        List<Object> args = new ArrayList<>();
        if (equipmentId != null) {
            sql.append(" AND e.code = ?");
            args.add(equipmentId);
        }
        if (parameterCode != null) {
            sql.append(" AND p.code = ?");
            args.add(parameterCode);
        }
        if (channelId != null) {
            sql.append(" AND m.channel_id = ?");
            args.add(channelId);
        }
        if (from != null) {
            sql.append(" AND m.ts >= ?");
            args.add(Timestamp.from(from));
        }
        if (to != null) {
            sql.append(" AND m.ts <= ?");
            args.add(Timestamp.from(to));
        }
        sql.append(" ORDER BY m.ts DESC, m.channel_id LIMIT ?");
        args.add(limit);
        return jdbc.query(sql.toString(), (rs, i) -> new MeasurementDto(rs.getInt("channel_id"), rs.getString("eq"),
                rs.getString("pc"), ts(rs, "ts"), dbl(rs, "value"), rs.getString("validity"), rs.getString("rc"),
                rs.getString("rn")), args.toArray());
    }

    public List<ValidityRuleDto> validityRuleList() {
        return jdbc.query("""
                SELECT vr.id, t.code AS t_code, p.code, p.name, p.unit, vr.min_value, vr.max_value,
                       vr.max_rate_per_min, vr.stuck_hours, r.code AS reg, vr.clause
                FROM monitoring.validity_rule vr
                JOIN monitoring.equipment_type t ON t.id = vr.type_id
                JOIN monitoring.parameter p ON p.id = vr.parameter_id
                LEFT JOIN monitoring.regulations r ON r.id = vr.regulation_id
                ORDER BY vr.id""", (rs, i) -> new ValidityRuleDto(rs.getInt("id"), rs.getString("t_code"),
                rs.getString("code"), rs.getString("name"), rs.getString("unit"), rs.getBigDecimal("min_value"),
                rs.getBigDecimal("max_value"), rs.getBigDecimal("max_rate_per_min"), rs.getBigDecimal("stuck_hours"),
                rs.getString("reg"), rs.getString("clause")));
    }

    public ValidityRuleDto validityRule(int id) {
        return validityRuleList().stream().filter(r -> r.id() == id).findFirst().orElse(null);
    }

    public List<InvalidReasonDto> invalidReasons() {
        return jdbc.query("SELECT id, code, name FROM monitoring.invalid_reason ORDER BY id",
                (rs, i) -> new InvalidReasonDto(rs.getInt("id"), rs.getString("code"), rs.getString("name")));
    }

    public List<EventDto> events(String equipmentId, Instant from, Instant to, int limit) {
        StringBuilder sql = new StringBuilder("""
                SELECT ev.id, e.code AS eq, t.code AS tc, t.name AS tn, ev.ts, ev.value, ev.record_path
                FROM monitoring.event ev
                JOIN monitoring.equipment e ON e.id = ev.equipment_id
                JOIN monitoring.event_type t ON t.id = ev.event_type_id
                WHERE 1 = 1""");
        List<Object> args = new ArrayList<>();
        if (equipmentId != null && !equipmentId.isBlank()) {
            sql.append(" AND e.code = ?");
            args.add(equipmentId);
        }
        if (from != null) {
            sql.append(" AND ev.ts >= ?");
            args.add(Timestamp.from(from));
        }
        if (to != null) {
            sql.append(" AND ev.ts <= ?");
            args.add(Timestamp.from(to));
        }
        sql.append(" ORDER BY ev.ts DESC, ev.id DESC LIMIT ?");
        args.add(limit);
        return jdbc.query(sql.toString(), (rs, i) -> new EventDto(rs.getLong("id"), rs.getString("eq"),
                rs.getString("tc"), rs.getString("tn"), ts(rs, "ts"), rs.getBigDecimal("value"),
                rs.getString("record_path")), args.toArray());
    }

    public List<TestConditionDto> testConditionList() {
        return jdbc.query("""
                SELECT tc.id, tt.code AS tt, p.code, p.name, p.unit, tc.min_value, tc.max_value, r.code AS reg, tc.clause
                FROM monitoring.test_condition tc
                JOIN monitoring.test_type tt ON tt.id = tc.test_type_id
                JOIN monitoring.parameter p ON p.id = tc.parameter_id
                LEFT JOIN monitoring.regulations r ON r.id = tc.regulation_id ORDER BY tc.id""",
                (rs, i) -> new TestConditionDto(rs.getInt("id"), rs.getString("tt"), rs.getString("code"),
                        rs.getString("name"), rs.getString("unit"), rs.getBigDecimal("min_value"),
                        rs.getBigDecimal("max_value"), rs.getString("reg"), rs.getString("clause")));
    }

    public List<TestNormDto> testNormList() {
        return jdbc.query("""
                SELECT n.id, tt.code AS tt, t.code AS t_code, p.code, p.name, p.unit, n.min_value, n.max_value,
                       r.code AS reg, n.clause
                FROM monitoring.test_norm n
                JOIN monitoring.test_type tt ON tt.id = n.test_type_id
                JOIN monitoring.equipment_type t ON t.id = n.type_id
                JOIN monitoring.parameter p ON p.id = n.parameter_id
                LEFT JOIN monitoring.regulations r ON r.id = n.regulation_id ORDER BY n.id""",
                (rs, i) -> new TestNormDto(rs.getInt("id"), rs.getString("tt"), rs.getString("t_code"),
                        rs.getString("code"), rs.getString("name"), rs.getString("unit"),
                        rs.getBigDecimal("min_value"), rs.getBigDecimal("max_value"), rs.getString("reg"),
                        rs.getString("clause")));
    }

    private static Double dbl(ResultSet rs, String col) throws SQLException {
        java.math.BigDecimal b = rs.getBigDecimal(col);
        return b == null ? null : b.doubleValue();
    }

    private static Instant ts(ResultSet rs, String col) throws SQLException {
        Timestamp t = rs.getTimestamp(col);
        return t == null ? null : t.toInstant();
    }
}
