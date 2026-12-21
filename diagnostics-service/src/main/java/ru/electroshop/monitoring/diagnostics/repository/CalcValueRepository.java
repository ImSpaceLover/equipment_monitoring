package ru.electroshop.monitoring.diagnostics.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * calc_value (owned, hypertable) writes and time-series reads; measurement is only read (joined via channel).
 */
@Repository
public class CalcValueRepository {

    public record CalcRow(int equipmentParameterId, int methodId, Instant ts, double value) {
    }

    /** One point of a series: bucket start, equipment_parameter id, value (average in the bucket). */
    public record SeriesPoint(Instant ts, int equipmentParameterId, double value) {
    }

    public record TimedValue(Instant ts, double value) {
    }

    private final JdbcTemplate jdbc;

    public CalcValueRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insertBatch(List<CalcRow> rows) {
        if (rows.isEmpty()) {
            return;
        }
        jdbc.batchUpdate("""
                INSERT INTO calc_value (equipment_parameter_id, method_id, ts, value) VALUES (?, ?, ?, ?)
                ON CONFLICT DO NOTHING
                """, rows, rows.size(), (ps, r) -> {
            ps.setInt(1, r.equipmentParameterId());
            ps.setInt(2, r.methodId());
            ps.setTimestamp(3, Timestamp.from(r.ts()));
            ps.setDouble(4, r.value());
        });
    }

    /** Latest value at or before ts (ts null = latest overall). */
    public Optional<TimedValue> valueAtOrBefore(int epId, int methodId, Instant ts) {
        if (ts == null) {
            return jdbc.query("""
                    SELECT ts, value FROM calc_value WHERE equipment_parameter_id = ? AND method_id = ?
                    ORDER BY ts DESC LIMIT 1
                    """, (rs, i) -> new TimedValue(rs.getTimestamp(1).toInstant(), rs.getDouble(2)), epId, methodId)
                    .stream().findFirst();
        }
        return jdbc.query("""
                SELECT ts, value FROM calc_value WHERE equipment_parameter_id = ? AND method_id = ? AND ts <= ?
                ORDER BY ts DESC LIMIT 1
                """, (rs, i) -> new TimedValue(rs.getTimestamp(1).toInstant(), rs.getDouble(2)), epId, methodId,
                Timestamp.from(ts)).stream().findFirst();
    }

    /** First and last ts of the calc_value rows of one equipment parameter and method (empty if none). */
    public Optional<Instant[]> extent(int epId, int methodId) {
        Optional<Instant> first = jdbc.query("""
                SELECT ts FROM calc_value WHERE equipment_parameter_id = ? AND method_id = ?
                ORDER BY ts ASC LIMIT 1
                """, (rs, i) -> rs.getTimestamp(1).toInstant(), epId, methodId).stream().findFirst();
        if (first.isEmpty()) {
            return Optional.empty();
        }
        Instant last = valueAtOrBefore(epId, methodId, null).map(TimedValue::ts).orElse(first.get());
        return Optional.of(new Instant[]{first.get(), last});
    }

    /** Value exactly at ts. */
    public Optional<Double> valueAt(int epId, int methodId, Instant ts) {
        return jdbc.query("SELECT value FROM calc_value WHERE equipment_parameter_id = ? AND method_id = ? AND ts = ?",
                (rs, i) -> rs.getDouble(1), epId, methodId, Timestamp.from(ts)).stream().findFirst();
    }

    /** calc_value series averaged into buckets of bucketSeconds, [from, to]. */
    public List<SeriesPoint> calcSeries(Collection<Integer> epIds, int methodId, Instant from, Instant to,
                                        long bucketSeconds) {
        return calcSeries(epIds, methodId, from, to, bucketSeconds, false);
    }

    /** calc_value series in buckets of bucketSeconds, [from, to]: average, or maximum (levels) if max. */
    public List<SeriesPoint> calcSeries(Collection<Integer> epIds, int methodId, Instant from, Instant to,
                                        long bucketSeconds, boolean max) {
        if (epIds.isEmpty()) {
            return List.of();
        }
        String in = epIds.stream().map(String::valueOf).collect(Collectors.joining(","));
        String agg = max ? "max(value)" : "avg(value)";
        return jdbc.query("""
                SELECT to_timestamp(floor(extract(epoch FROM ts) / ?) * ?) AS b, equipment_parameter_id, %s
                FROM calc_value
                WHERE equipment_parameter_id IN (%s) AND method_id = ? AND ts >= ? AND ts <= ?
                GROUP BY b, equipment_parameter_id ORDER BY b
                """.formatted(agg, in), (rs, i) -> new SeriesPoint(rs.getTimestamp(1).toInstant(), rs.getInt(2),
                rs.getDouble(3)), bucketSeconds, bucketSeconds, methodId, Timestamp.from(from), Timestamp.from(to));
    }

    /** Valid measurements (via channel.equipment_parameter_id) averaged into buckets, [from, to]. */
    public List<SeriesPoint> measurementSeries(Collection<Integer> epIds, Instant from, Instant to,
                                               long bucketSeconds) {
        if (epIds.isEmpty()) {
            return List.of();
        }
        String in = epIds.stream().map(String::valueOf).collect(Collectors.joining(","));
        return jdbc.query("""
                SELECT to_timestamp(floor(extract(epoch FROM m.ts) / ?) * ?) AS b, c.equipment_parameter_id,
                       avg(m.value)
                FROM measurement m JOIN channel c ON c.id = m.channel_id
                WHERE c.equipment_parameter_id IN (%s) AND m.ts >= ? AND m.ts <= ?
                  AND m.validity <> 'invalid' AND m.value IS NOT NULL
                GROUP BY b, c.equipment_parameter_id ORDER BY b
                """.formatted(in), (rs, i) -> new SeriesPoint(rs.getTimestamp(1).toInstant(), rs.getInt(2),
                rs.getDouble(3)), bucketSeconds, bucketSeconds, Timestamp.from(from), Timestamp.from(to));
    }

    /** Average of valid measurements of a parameter in [from, to). */
    public Optional<Double> measurementAverage(int epId, Instant from, Instant to) {
        List<Double> r = new ArrayList<>(jdbc.query("""
                SELECT avg(m.value) FROM measurement m JOIN channel c ON c.id = m.channel_id
                WHERE c.equipment_parameter_id = ? AND m.ts >= ? AND m.ts < ?
                  AND m.validity <> 'invalid' AND m.value IS NOT NULL
                """, (rs, i) -> rs.getObject(1) == null ? null : rs.getDouble(1), epId, Timestamp.from(from),
                Timestamp.from(to)));
        return r.isEmpty() ? Optional.empty() : Optional.ofNullable(r.get(0));
    }
}
