package ru.electroshop.monitoring.collector.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import ru.electroshop.monitoring.collector.dto.ChannelInfo;
import ru.electroshop.monitoring.collector.dto.EquipmentDto;
import ru.electroshop.monitoring.collector.dto.FailureDto;
import ru.electroshop.monitoring.collector.dto.PassportValueDto;
import ru.electroshop.monitoring.collector.dto.SessionDto;
import ru.electroshop.monitoring.collector.dto.TypeParameterDto;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** Read models (joins) of the collector, plain SQL over the monitoring schema. */
@Repository
public class CollectorQueries {
    private final JdbcTemplate jdbc;

    public CollectorQueries(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Channels of active connections with equipment code and parameter. */
    public List<ChannelInfo> activeChannels() {
        return jdbc.query("""
                SELECT c.id, c.connection_id, c.signal_address, c.scale, c.offset_value, c.max_delay_s,
                       e.code AS eq_code, p.code AS p_code, p.name AS p_name, p.unit, p.data_type
                FROM monitoring.channel c
                JOIN monitoring.asutp_connection a ON a.id = c.connection_id
                JOIN monitoring.equipment_parameter ep ON ep.id = c.equipment_parameter_id
                JOIN monitoring.equipment e ON e.id = ep.equipment_id
                JOIN monitoring.parameter p ON p.id = ep.parameter_id
                WHERE a.is_active
                ORDER BY c.id""",
                (rs, i) -> new ChannelInfo(rs.getInt("id"), rs.getInt("connection_id"), rs.getString("signal_address"),
                        rs.getDouble("scale"), rs.getDouble("offset_value"), rs.getInt("max_delay_s"),
                        rs.getString("eq_code"), rs.getString("p_code"), rs.getString("p_name"),
                        rs.getString("unit"), rs.getString("data_type")));
    }

    private static final String FAILURE_SELECT = """
            SELECT f.id, f.kind, f.status, f.connection_id, a.name AS connection_name, f.channel_id,
                   e.code AS eq_code, p.code AS p_code, p.name AS p_name, f.description, f.detected_at,
                   f.resolved_at, f.confirmed_by, u.login
            FROM monitoring.system_failure f
            LEFT JOIN monitoring.asutp_connection a ON a.id = f.connection_id
            LEFT JOIN monitoring.channel c ON c.id = f.channel_id
            LEFT JOIN monitoring.equipment_parameter ep ON ep.id = c.equipment_parameter_id
            LEFT JOIN monitoring.equipment e ON e.id = ep.equipment_id
            LEFT JOIN monitoring.parameter p ON p.id = ep.parameter_id
            LEFT JOIN monitoring.app_user u ON u.id = f.confirmed_by
            """;

    /** status: open | resolved | closed | all (null = all). */
    public List<FailureDto> failures(String status, int limit) {
        return failures(status, null, null, null, limit);
    }

    /**
     * Failures, newest first. status: open | resolved | closed | all (null = all). equipmentCode: failures of a
     * channel of the equipment, and connection failures (no channel) of a connection that serves the equipment.
     * from (inclusive) / to (exclusive) filter detected_at (wall time); null = unbounded.
     */
    public List<FailureDto> failures(String status, String equipmentCode, Instant from, Instant to, int limit) {
        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder(FAILURE_SELECT).append(" WHERE 1=1");
        if (status != null && !"all".equals(status)) {
            sql.append(" AND f.status = ?");
            args.add(status);
        }
        if (equipmentCode != null && !equipmentCode.isBlank()) {
            sql.append(" AND ").append("""
                    (e.code = ? OR (f.channel_id IS NULL AND f.connection_id IN (
                         SELECT c2.connection_id FROM monitoring.channel c2
                         JOIN monitoring.equipment_parameter ep2 ON ep2.id = c2.equipment_parameter_id
                         JOIN monitoring.equipment e2 ON e2.id = ep2.equipment_id WHERE e2.code = ?)))""");
            args.add(equipmentCode.trim());
            args.add(equipmentCode.trim());
        }
        if (from != null) {
            sql.append(" AND f.detected_at >= ?");
            args.add(Timestamp.from(from));
        }
        if (to != null) {
            sql.append(" AND f.detected_at < ?");
            args.add(Timestamp.from(to));
        }
        sql.append(" ORDER BY f.detected_at DESC, f.id DESC LIMIT ?");
        args.add(limit);
        return jdbc.query(sql.toString(), this::mapFailure, args.toArray());
    }

    public FailureDto failure(long id) {
        List<FailureDto> l = jdbc.query(FAILURE_SELECT + " WHERE f.id = ?", this::mapFailure, id);
        return l.isEmpty() ? null : l.getFirst();
    }

    private FailureDto mapFailure(ResultSet rs, int i) throws SQLException {
        String kind = rs.getString("kind");
        boolean connectionKind = "connection".equals(kind);
        return new FailureDto(rs.getLong("id"), kind, rs.getString("status"),
                (Integer) rs.getObject("connection_id"), rs.getString("connection_name"),
                (Integer) rs.getObject("channel_id"), rs.getString("eq_code"),
                connectionKind ? null : rs.getString("p_code"), connectionKind ? null : rs.getString("p_name"),
                rs.getString("description"), ts(rs, "detected_at"), ts(rs, "resolved_at"),
                (Integer) rs.getObject("confirmed_by"), rs.getString("login"));
    }

    public List<SessionDto> sessions(Integer connectionId, int limit) {
        String sql = """
                SELECT s.id, s.connection_id, a.name, s.connected_at, s.disconnected_at, s.last_packet_at,
                       s.packets_received
                FROM monitoring.comm_session s JOIN monitoring.asutp_connection a ON a.id = s.connection_id
                """ + (connectionId != null ? " WHERE s.connection_id = ?" : "")
                + " ORDER BY s.connected_at DESC, s.id DESC LIMIT ?";
        Object[] args = connectionId != null ? new Object[]{connectionId, limit} : new Object[]{limit};
        return jdbc.query(sql, (rs, i) -> new SessionDto(rs.getLong("id"), rs.getInt("connection_id"),
                rs.getString("name"), ts(rs, "connected_at"), ts(rs, "disconnected_at"), ts(rs, "last_packet_at"),
                rs.getLong("packets_received")), args);
    }

    public List<EquipmentDto> equipment(String code) {
        String sql = """
                SELECT e.id, e.code, e.name, t.code AS t_code, t.name AS t_name, pe.code AS parent_code,
                       e.location, e.commissioned_at, e.status
                FROM monitoring.equipment e
                JOIN monitoring.equipment_type t ON t.id = e.type_id
                LEFT JOIN monitoring.equipment pe ON pe.id = e.parent_id
                """ + (code != null ? " WHERE e.code = ?" : "") + " ORDER BY e.code";
        Object[] args = code != null ? new Object[]{code} : new Object[0];
        return jdbc.query(sql, (rs, i) -> new EquipmentDto(rs.getInt("id"), rs.getString("code"),
                rs.getString("name"), rs.getString("t_code"), rs.getString("t_name"), rs.getString("parent_code"),
                rs.getString("location"), rs.getObject("commissioned_at", java.time.LocalDate.class),
                rs.getString("status"), null), args);
    }

    /** Current values (valid_to is null) of the static parameters of an equipment. */
    public List<PassportValueDto> passport(int equipmentId) {
        return jdbc.query("""
                SELECT p.code, p.name, p.unit, p.kind, v.value_num, v.value_text, v.valid_from, v.source
                FROM monitoring.parameter_value v
                JOIN monitoring.equipment_parameter ep ON ep.id = v.equipment_parameter_id
                JOIN monitoring.parameter p ON p.id = ep.parameter_id
                LEFT JOIN monitoring.type_parameter tp ON tp.parameter_id = p.id
                     AND tp.type_id = (SELECT type_id FROM monitoring.equipment WHERE id = ep.equipment_id)
                WHERE ep.equipment_id = ? AND v.valid_to IS NULL
                ORDER BY tp.display_order NULLS LAST, p.code""",
                (rs, i) -> new PassportValueDto(rs.getString("code"), rs.getString("name"), rs.getString("unit"),
                        rs.getString("kind"), rs.getBigDecimal("value_num"), rs.getString("value_text"),
                        ts(rs, "valid_from"), rs.getString("source")), equipmentId);
    }

    public List<TypeParameterDto> typeParameters(int typeId) {
        return jdbc.query("""
                SELECT t.code AS t_code, p.code, p.name, p.unit, p.kind, tp.is_required, tp.display_order
                FROM monitoring.type_parameter tp
                JOIN monitoring.equipment_type t ON t.id = tp.type_id
                JOIN monitoring.parameter p ON p.id = tp.parameter_id
                WHERE tp.type_id = ?
                ORDER BY tp.display_order NULLS LAST, p.code""",
                (rs, i) -> new TypeParameterDto(rs.getString("t_code"), rs.getString("code"), rs.getString("name"),
                        rs.getString("unit"), rs.getString("kind"), rs.getBoolean("is_required"),
                        (Integer) rs.getObject("display_order")), typeId);
    }

    /** Equipment code of a channel (null if unknown). */
    public String equipmentCodeOfChannel(int channelId) {
        List<String> l = jdbc.queryForList("""
                SELECT e.code FROM monitoring.channel c
                JOIN monitoring.equipment_parameter ep ON ep.id = c.equipment_parameter_id
                JOIN monitoring.equipment e ON e.id = ep.equipment_id WHERE c.id = ?""", String.class, channelId);
        return l.isEmpty() ? null : l.getFirst();
    }

    private static Instant ts(ResultSet rs, String col) throws SQLException {
        Timestamp t = rs.getTimestamp(col);
        return t == null ? null : t.toInstant();
    }
}
