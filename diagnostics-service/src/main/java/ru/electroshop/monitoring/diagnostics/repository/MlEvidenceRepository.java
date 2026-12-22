package ru.electroshop.monitoring.diagnostics.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import ru.electroshop.monitoring.common.messages.MlResidual;

import java.sql.Timestamp;
import java.sql.Types;

/** ml_evidence (V6, owned): one row per (equipment, model hour, model version) as published on ml.residual. */
@Repository
public class MlEvidenceRepository {
    private final JdbcTemplate jdbc;

    public MlEvidenceRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Inserts the evidence of a residual; a Kafka replay of the same (equipment, hour, version) adds nothing.
     *
     * @return true if a row was inserted, false if it already existed
     */
    public boolean insert(int equipmentId, MlResidual r) {
        return jdbc.update(con -> {
            var ps = con.prepareStatement("""
                    INSERT INTO ml_evidence (equipment_id, hour_start, model_version, measured, predicted, e, fit,
                                             level, exceed_count, window_size, window_continuous)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT (equipment_id, hour_start, model_version) DO NOTHING
                    """);
            ps.setInt(1, equipmentId);
            ps.setTimestamp(2, Timestamp.from(r.ts()));
            ps.setString(3, r.modelVersion());
            setDouble(ps, 4, r.measured());
            setDouble(ps, 5, r.predicted());
            setDouble(ps, 6, r.E());
            setDouble(ps, 7, r.fit());
            setInt(ps, 8, r.level());
            setInt(ps, 9, r.exceedCount());
            setInt(ps, 10, r.windowSize());
            if (r.windowContinuous() == null) {
                ps.setNull(11, Types.BOOLEAN);
            } else {
                ps.setBoolean(11, r.windowContinuous());
            }
            return ps;
        }) > 0;
    }

    private static void setDouble(java.sql.PreparedStatement ps, int i, Double v) throws java.sql.SQLException {
        if (v == null || v.isNaN() || v.isInfinite()) {
            ps.setNull(i, Types.NUMERIC);
        } else {
            ps.setDouble(i, v);
        }
    }

    private static void setInt(java.sql.PreparedStatement ps, int i, Integer v) throws java.sql.SQLException {
        if (v == null) {
            ps.setNull(i, Types.SMALLINT);
        } else {
            ps.setInt(i, v);
        }
    }
}
