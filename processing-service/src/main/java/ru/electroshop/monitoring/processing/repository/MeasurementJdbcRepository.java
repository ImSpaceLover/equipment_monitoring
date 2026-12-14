package ru.electroshop.monitoring.processing.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.List;

/** Batched inserts into the measurement hypertable (duplicates of (channel_id, ts) are ignored). */
@Repository
public class MeasurementJdbcRepository {
    static final String INSERT = "INSERT INTO monitoring.measurement (channel_id, ts, value, validity, reason_id)"
            + " VALUES (?, ?, ?, ?, ?) ON CONFLICT DO NOTHING";

    /** One row of table measurement. */
    public record Row(int channelId, Instant ts, Double value, String validity, Integer reasonId) {
    }

    private final JdbcTemplate jdbc;

    public MeasurementJdbcRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insertBatch(List<Row> rows) {
        jdbc.batchUpdate(INSERT, rows, rows.size(), MeasurementJdbcRepository::bind);
    }

    public void insert(Row row) {
        jdbc.update(INSERT, ps -> bind(ps, row));
    }

    private static void bind(PreparedStatement ps, Row r) throws SQLException {
        ps.setInt(1, r.channelId());
        ps.setTimestamp(2, Timestamp.from(r.ts()));
        if (r.value() != null) {
            ps.setDouble(3, r.value());
        } else {
            ps.setNull(3, Types.NUMERIC);
        }
        ps.setString(4, r.validity());
        if (r.reasonId() != null) {
            ps.setInt(5, r.reasonId());
        } else {
            ps.setNull(5, Types.INTEGER);
        }
    }
}
