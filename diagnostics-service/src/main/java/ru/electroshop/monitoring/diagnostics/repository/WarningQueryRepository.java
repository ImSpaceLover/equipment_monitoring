package ru.electroshop.monitoring.diagnostics.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import ru.electroshop.monitoring.diagnostics.dto.WarningDto;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Read model of warnings joined with equipment, rule, parameter, user and ML model. */
@Repository
public class WarningQueryRepository {
    private static final String SELECT = """
            SELECT w.id, e.code, e.name, w.source, p.code, p.name, w.level, w.value, r.threshold, w.raised_at,
                   w.hold_until, w.reset_at, w.status, u.login, w.ack_at, mm.version
            FROM warning w
            JOIN equipment e ON e.id = w.equipment_id
            LEFT JOIN rule r ON r.id = w.rule_id
            LEFT JOIN parameter p ON p.id = r.parameter_id
            LEFT JOIN app_user u ON u.id = w.ack_user_id
            LEFT JOIN ml_model mm ON mm.id = w.ml_model_id
            """;

    private final JdbcTemplate jdbc;

    public WarningQueryRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * @param statuses null = all
     */
    public List<WarningDto> find(List<String> statuses, String equipmentCode, Instant from, Instant to, int limit) {
        StringBuilder sql = new StringBuilder(SELECT).append(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (statuses != null && !statuses.isEmpty()) {
            sql.append(" AND w.status IN (").append(String.join(",", statuses.stream().map(s -> "?").toList()))
                    .append(")");
            args.addAll(statuses);
        }
        if (equipmentCode != null && !equipmentCode.isBlank()) {
            sql.append(" AND e.code = ?");
            args.add(equipmentCode);
        }
        if (from != null) {
            sql.append(" AND w.raised_at >= ?");
            args.add(Timestamp.from(from));
        }
        if (to != null) {
            sql.append(" AND w.raised_at <= ?");
            args.add(Timestamp.from(to));
        }
        sql.append(" ORDER BY w.raised_at DESC, w.id DESC LIMIT ?");
        args.add(limit);
        return jdbc.query(sql.toString(), WarningQueryRepository::map, args.toArray());
    }

    /**
     * Open warnings (active + acknowledged) of one unit ordered by level desc, raised_at desc, id; keyset page
     * after the given (level, raisedAt, id) position (all null = first page).
     */
    public List<WarningDto> findOpen(int equipmentId, Integer afterLevel, Instant afterRaisedAt, Long afterId,
                                     int limit) {
        StringBuilder sql = new StringBuilder(SELECT)
                .append(" WHERE w.equipment_id = ? AND w.status IN ('active', 'acknowledged')");
        List<Object> args = new ArrayList<>();
        args.add(equipmentId);
        if (afterLevel != null && afterRaisedAt != null && afterId != null) {
            Timestamp r = Timestamp.from(afterRaisedAt);
            sql.append(" AND (w.level < ? OR (w.level = ? AND w.raised_at < ?)"
                    + " OR (w.level = ? AND w.raised_at = ? AND w.id > ?))");
            args.addAll(List.of(afterLevel, afterLevel, r, afterLevel, r, afterId));
        }
        sql.append(" ORDER BY w.level DESC, w.raised_at DESC, w.id ASC LIMIT ?");
        args.add(limit);
        return jdbc.query(sql.toString(), WarningQueryRepository::map, args.toArray());
    }

    public Optional<WarningDto> findById(long id) {
        return jdbc.query(SELECT + " WHERE w.id = ?", WarningQueryRepository::map, id).stream().findFirst();
    }

    /** Highest level of the active warnings of the equipment (0 if none). */
    public int maxActiveLevel(int equipmentId) {
        Integer l = jdbc.queryForObject("""
                SELECT coalesce(max(level), 0) FROM warning
                WHERE equipment_id = ? AND status = 'active'
                """, Integer.class, equipmentId);
        return l == null ? 0 : l;
    }

    private static WarningDto map(ResultSet rs, int i) throws SQLException {
        return new WarningDto(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                rs.getString(6), rs.getInt(7), dbl(rs, 8), dbl(rs, 9), ts(rs, 10), ts(rs, 11), ts(rs, 12),
                rs.getString(13), rs.getString(14), ts(rs, 15), rs.getString(16));
    }

    private static Double dbl(ResultSet rs, int c) throws SQLException {
        Object o = rs.getObject(c);
        return o == null ? null : ((Number) o).doubleValue();
    }

    private static Instant ts(ResultSet rs, int c) throws SQLException {
        Timestamp t = rs.getTimestamp(c);
        return t == null ? null : t.toInstant();
    }
}
