package ru.electroshop.monitoring.reports.repository;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import ru.electroshop.monitoring.reports.dto.ReportDtos.EventRow;
import ru.electroshop.monitoring.reports.dto.ReportDtos.FailureRow;
import ru.electroshop.monitoring.reports.dto.ReportDtos.ProtocolRow;
import ru.electroshop.monitoring.reports.dto.ReportDtos.ScheduleRow;
import ru.electroshop.monitoring.reports.dto.ReportDtos.UserRef;
import ru.electroshop.monitoring.reports.dto.ReportDtos.WarningRow;

import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/** Read-only JDBC access to tables of other services (calc_value, warning, system_failure, protocol, event, ...). */
@Repository
public class ReportDataDao {
    private final NamedParameterJdbcTemplate jdbc;

    public ReportDataDao(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record Equipment(Integer id, String code, String name) {
    }

    public record CalcPoint(Instant ts, Double value) {
    }

    static OffsetDateTime odt(Instant i) {
        return i.atOffset(ZoneOffset.UTC);
    }

    static Double dbl(ResultSet rs, String c) throws SQLException {
        Object o = rs.getObject(c);
        return o == null ? null : ((Number) o).doubleValue();
    }

    static Instant inst(ResultSet rs, String c) throws SQLException {
        Timestamp t = rs.getTimestamp(c);
        return t == null ? null : t.toInstant();
    }

    static LocalDate date(ResultSet rs, String c) throws SQLException {
        Date d = rs.getDate(c);
        return d == null ? null : d.toLocalDate();
    }

    public List<Equipment> equipment() {
        return jdbc.query("SELECT id, code, name FROM equipment ORDER BY code",
                (rs, i) -> new Equipment(rs.getInt("id"), rs.getString("code"), rs.getString("name")));
    }

    public Optional<Equipment> equipment(String code) {
        return jdbc.query("SELECT id, code, name FROM equipment WHERE code = :c", new MapSqlParameterSource("c", code),
                (rs, i) -> new Equipment(rs.getInt("id"), rs.getString("code"), rs.getString("name"))).stream().findFirst();
    }

    public Optional<Equipment> equipmentById(Integer id) {
        return jdbc.query("SELECT id, code, name FROM equipment WHERE id = :id", new MapSqlParameterSource("id", id),
                (rs, i) -> new Equipment(rs.getInt("id"), rs.getString("code"), rs.getString("name"))).stream().findFirst();
    }

    /** Date (UTC) of the latest calc_value (model time), if any. */
    public Optional<LocalDate> latestModelDay() {
        List<Timestamp> l = jdbc.query("SELECT max(ts) AS m FROM calc_value", new MapSqlParameterSource(),
                (rs, i) -> rs.getTimestamp("m"));
        return l.isEmpty() || l.get(0) == null ? Optional.empty()
                : Optional.of(l.get(0).toInstant().atOffset(ZoneOffset.UTC).toLocalDate());
    }

    private static final String CALC = """
            SELECT cv.ts, cv.value FROM calc_value cv
            JOIN equipment_parameter ep ON ep.id = cv.equipment_parameter_id
            JOIN parameter p ON p.id = ep.parameter_id
            JOIN equipment e ON e.id = ep.equipment_id
            WHERE e.code = :eq AND p.code = :param AND cv.ts >= :from AND cv.ts < :to""";

    /** order: "cv.value DESC" (max), "cv.ts ASC" (first), "cv.ts DESC" (last). */
    public Optional<CalcPoint> calc(String eq, String param, Instant from, Instant to, String order) {
        MapSqlParameterSource p = new MapSqlParameterSource("eq", eq).addValue("param", param)
                .addValue("from", odt(from)).addValue("to", odt(to));
        return jdbc.query(CALC + " ORDER BY " + order + " LIMIT 1", p,
                (rs, i) -> new CalcPoint(inst(rs, "ts"), dbl(rs, "value"))).stream().findFirst();
    }

    /** Latest value of a calculated parameter before "to" (any time). */
    public Optional<CalcPoint> latestBefore(String eq, String param, Instant to) {
        return calc(eq, param, Instant.EPOCH, to, "cv.ts DESC");
    }

    /** Warnings raised in [from, to) or still open / reset after "from" (model time). */
    public List<WarningRow> warnings(Collection<String> eq, Instant from, Instant to) {
        MapSqlParameterSource p = new MapSqlParameterSource("eq", eq).addValue("from", odt(from)).addValue("to", odt(to));
        return jdbc.query("""
                SELECT w.id, e.code AS eq, w.raised_at, w.level, w.source, w.value, w.status, w.ack_at, w.reset_at,
                       r.threshold, r.comparison,
                       COALESCE(p.code, p2.code, CASE WHEN w.source = 'ml' THEN 'ML_RESIDUAL_LEVEL' END) AS pcode,
                       COALESCE(p.name, p2.name, pm.name) AS pname,
                       COALESCE(r.threshold, tn.min_value, tn.max_value) AS setpoint
                FROM warning w JOIN equipment e ON e.id = w.equipment_id
                LEFT JOIN rule r ON r.id = w.rule_id
                LEFT JOIN parameter p ON p.id = r.parameter_id
                LEFT JOIN test_norm tn ON tn.id = w.test_norm_id
                LEFT JOIN parameter p2 ON p2.id = tn.parameter_id
                LEFT JOIN parameter pm ON pm.code = 'ML_RESIDUAL_LEVEL'
                WHERE e.code IN (:eq) AND w.raised_at < :to
                  AND (w.raised_at >= :from OR (w.status <> 'reset' AND w.reset_at IS NULL) OR w.reset_at >= :from)
                ORDER BY w.raised_at, w.id""", p,
                (rs, i) -> new WarningRow(rs.getLong("id"), rs.getString("eq"), inst(rs, "raised_at"),
                        rs.getInt("level"), rs.getString("source"), rs.getString("pcode"), rs.getString("pname"),
                        dbl(rs, "value"), dbl(rs, "setpoint"), rs.getString("comparison"), rs.getString("status"),
                        inst(rs, "ack_at"), inst(rs, "reset_at")));
    }

    /** System failures detected in [from, to) or still open (wall time); equipment by channel, or none. */
    public List<FailureRow> failures(Collection<String> eq, Instant from, Instant to) {
        MapSqlParameterSource p = new MapSqlParameterSource("eq", eq).addValue("from", odt(from)).addValue("to", odt(to));
        return jdbc.query("""
                SELECT sf.id, sf.kind, e.code AS eq, sf.channel_id, sf.description, sf.detected_at, sf.resolved_at, sf.status
                FROM system_failure sf
                LEFT JOIN channel c ON c.id = sf.channel_id
                LEFT JOIN equipment_parameter ep ON ep.id = c.equipment_parameter_id
                LEFT JOIN equipment e ON e.id = ep.equipment_id
                WHERE (e.code IS NULL OR e.code IN (:eq)) AND sf.detected_at < :to
                  AND (sf.detected_at >= :from OR sf.status = 'open')
                ORDER BY sf.detected_at, sf.id""", p,
                (rs, i) -> new FailureRow(rs.getLong("id"), rs.getString("kind"), rs.getString("eq"),
                        (Integer) rs.getObject("channel_id"), rs.getString("description"), inst(rs, "detected_at"),
                        inst(rs, "resolved_at"), rs.getString("status")));
    }

    /** Protocols with test_date in [from, to] (wall dates). */
    public List<ProtocolRow> protocols(Collection<String> eq, LocalDate from, LocalDate to) {
        MapSqlParameterSource p = new MapSqlParameterSource("eq", eq).addValue("from", from).addValue("to", to);
        return jdbc.query("""
                SELECT pr.id, pr.number, pr.revision, e.code AS eq, tt.code AS tt_code, tt.name AS tt_name,
                       pr.test_date, pr.status
                FROM protocol pr JOIN equipment_test_type ett ON ett.id = pr.equipment_test_type_id
                JOIN equipment e ON e.id = ett.equipment_id JOIN test_type tt ON tt.id = ett.test_type_id
                WHERE e.code IN (:eq) AND pr.test_date BETWEEN :from AND :to
                ORDER BY pr.test_date, pr.number, pr.revision""", p,
                (rs, i) -> new ProtocolRow(rs.getInt("id"), rs.getString("number"), rs.getInt("revision"),
                        rs.getString("eq"), rs.getString("tt_code"), rs.getString("tt_name"), date(rs, "test_date"),
                        rs.getString("status")));
    }

    /** Events (short circuits etc.) in [from, to) (model time). */
    public List<EventRow> events(Collection<String> eq, Instant from, Instant to) {
        MapSqlParameterSource p = new MapSqlParameterSource("eq", eq).addValue("from", odt(from)).addValue("to", odt(to));
        return jdbc.query("""
                SELECT ev.id, e.code AS eq, et.code AS type_code, et.name AS type_name, ev.ts, ev.value
                FROM event ev JOIN equipment e ON e.id = ev.equipment_id JOIN event_type et ON et.id = ev.event_type_id
                WHERE e.code IN (:eq) AND ev.ts >= :from AND ev.ts < :to ORDER BY ev.ts, ev.id""", p,
                (rs, i) -> new EventRow(rs.getLong("id"), rs.getString("eq"), rs.getString("type_code"),
                        rs.getString("type_name"), inst(rs, "ts"), dbl(rs, "value")));
    }

    /** Schedule items of the equipment (all), ordered by next date. */
    public List<ScheduleRow> schedule(Collection<String> eq) {
        return jdbc.query("""
                SELECT ett.id, e.code AS eq, tt.code AS tt_code, tt.name AS tt_name, ett.next_date, ett.status
                FROM equipment_test_type ett JOIN equipment e ON e.id = ett.equipment_id
                JOIN test_type tt ON tt.id = ett.test_type_id
                WHERE e.code IN (:eq) ORDER BY e.code, ett.next_date NULLS LAST""", new MapSqlParameterSource("eq", eq),
                (rs, i) -> new ScheduleRow(rs.getInt("id"), rs.getString("eq"), rs.getString("tt_code"),
                        rs.getString("tt_name"), date(rs, "next_date"), rs.getString("status")));
    }

    public Optional<ScheduleRow> scheduleItem(Integer id) {
        return jdbc.query("""
                SELECT ett.id, e.code AS eq, tt.code AS tt_code, tt.name AS tt_name, ett.next_date, ett.status
                FROM equipment_test_type ett JOIN equipment e ON e.id = ett.equipment_id
                JOIN test_type tt ON tt.id = ett.test_type_id WHERE ett.id = :id""", new MapSqlParameterSource("id", id),
                (rs, i) -> new ScheduleRow(rs.getInt("id"), rs.getString("eq"), rs.getString("tt_code"),
                        rs.getString("tt_name"), date(rs, "next_date"), rs.getString("status"))).stream().findFirst();
    }

    public List<String> reportEquipment(Integer reportId) {
        return jdbc.query("""
                SELECT e.code FROM report_equipment re JOIN equipment e ON e.id = re.equipment_id
                WHERE re.report_id = :id ORDER BY e.code""", new MapSqlParameterSource("id", reportId),
                (rs, i) -> rs.getString(1));
    }

    public void addReportEquipment(Integer reportId, Integer equipmentId) {
        jdbc.update("INSERT INTO report_equipment (report_id, equipment_id) VALUES (:r, :e)",
                new MapSqlParameterSource("r", reportId).addValue("e", equipmentId));
    }

    public UserRef user(Integer id) {
        if (id == null) {
            return null;
        }
        return jdbc.query("SELECT id, login, full_name FROM app_user WHERE id = :id", new MapSqlParameterSource("id", id),
                        (rs, i) -> new UserRef(rs.getInt("id"), rs.getString("login"), rs.getString("full_name")))
                .stream().findFirst().orElse(new UserRef(id, null, null));
    }

    public Optional<Integer> userIdByLogin(String login) {
        return jdbc.query("SELECT id FROM app_user WHERE login = :l", new MapSqlParameterSource("l", login),
                (rs, i) -> rs.getInt(1)).stream().findFirst();
    }
}
