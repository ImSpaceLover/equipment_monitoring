package ru.electroshop.monitoring.diagnostics.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementCreator;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Read model of the engineer monitor (Cobalt API-01..03): set-based, parameterized queries over measurement,
 * calc_value, ml_evidence, parameter_value, event and warning. Every query covers a whole set of units or
 * (window, key) pairs, so a snapshot or a series request costs a fixed number of statements. Series pairs are passed
 * as parallel arrays and expanded with unnest; buckets use TimescaleDB time_bucket with origin = window start.
 * Callers run the statements inside one read-only transaction.
 */
@Repository
public class MonitorRepository {

    public record UnitRow(int id, String code, String name, String location) {
    }

    /** Latest sampled minute of one channel and the classification of the samples in that minute. */
    public record LatestMinute(int equipmentId, String code, Instant minute, int valid, int restored, int invalid,
                               Double meanValid, Double lastValid, Double meanRestored) {
    }

    public record TimedValue(int equipmentId, String code, Instant ts, double value) {
    }

    public record EvidenceRow(int equipmentId, Instant hour, String modelVersion, Double measured, Double predicted,
                              Double e, Double fit, Integer level, Integer exceedCount, Integer windowSize,
                              Boolean windowContinuous) {
    }

    public record PassportRow(int equipmentId, String code, double value, Instant validFrom, Instant validTo,
                              String source) {
    }

    public record WarningCounts(int equipmentId, int active, int acknowledged, int maxActiveLevel) {
    }

    public record HourMean(int equipmentId, Instant hour, double mean) {
    }

    /** One (window, key) pair of a series request: equipment_parameter id, window [from, to), bucket step. */
    public record Pair(int pid, int equipmentParameterId, Instant from, Instant to, int step, int ratedEp) {
    }

    /**
     * Bucket of minute data. valid / restored / invalid count minutes: valid = at least one valid sample,
     * restored = only restored samples, invalid = only invalid samples (or, for K, no positive rated current:
     * noRated). Statistics are over the per-minute means of valid samples.
     */
    public record MinuteBucket(int pid, Instant bucket, int valid, int restored, int invalid, int noRated,
                               Double mean, Double min, Double max, Double last, Double restoredMean,
                               Double restoredLast) {
    }

    public record CountBucket(int pid, Instant bucket, int count) {
    }

    /** First and last timestamp (start of the last sample) of a key; null when there is no data. */
    public record Span(Instant first, Instant last) {
    }

    private final JdbcTemplate jdbc;

    public MonitorRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ------------------------------------------------------------------ units

    /** Accessible TSN: equipment whose type applies the thermal method, not decommissioned. */
    public List<UnitRow> units(String thermalMethodCode) {
        return jdbc.query("""
                SELECT e.id, e.code, e.name, e.location
                FROM equipment e
                JOIN type_method tm ON tm.type_id = e.type_id AND tm.is_active
                JOIN method m ON m.id = tm.method_id AND m.code = ?
                WHERE e.status <> 'decommissioned'
                """, (rs, i) -> new UnitRow(rs.getInt(1), rs.getString(2), rs.getString(3), rs.getString(4)),
                thermalMethodCode);
    }

    // ------------------------------------------------------------------ snapshot

    /**
     * Latest sampled minute of every measured (non-EVENT) channel of the units, with the validity of that minute.
     * The maximum is the telemetry watermark; EVENT channels are excluded (their timestamps come from event payloads).
     */
    public List<LatestMinute> latestMinutes(Collection<Integer> equipmentIds) {
        return query("""
                WITH ch AS (
                    SELECT c.id AS channel_id, ep.equipment_id, p.code
                    FROM channel c
                    JOIN equipment_parameter ep ON ep.id = c.equipment_parameter_id AND ep.is_active
                    JOIN parameter p ON p.id = ep.parameter_id
                    WHERE ep.equipment_id = ANY(?) AND p.code <> 'EVENT'
                ), lst AS (
                    SELECT ch.channel_id, ch.equipment_id, ch.code, time_bucket(INTERVAL '1 minute', l.ts) AS minute
                    FROM ch
                    JOIN LATERAL (SELECT m.ts FROM measurement m WHERE m.channel_id = ch.channel_id
                                  ORDER BY m.ts DESC LIMIT 1) l ON true
                )
                SELECT lst.equipment_id, lst.code, lst.minute, a.n_valid, a.n_restored, a.n_invalid, a.mean_valid,
                       a.last_valid, a.mean_restored
                FROM lst
                JOIN LATERAL (
                    SELECT count(*) FILTER (WHERE m.validity = 'valid' AND m.value IS NOT NULL) AS n_valid,
                           count(*) FILTER (WHERE m.validity = 'restored' AND m.value IS NOT NULL) AS n_restored,
                           count(*) FILTER (WHERE m.validity = 'invalid' OR m.value IS NULL) AS n_invalid,
                           avg(m.value) FILTER (WHERE m.validity = 'valid' AND m.value IS NOT NULL) AS mean_valid,
                           (array_agg(m.value ORDER BY m.ts DESC)
                               FILTER (WHERE m.validity = 'valid' AND m.value IS NOT NULL))[1] AS last_valid,
                           avg(m.value) FILTER (WHERE m.validity = 'restored' AND m.value IS NOT NULL) AS mean_restored
                    FROM measurement m
                    WHERE m.channel_id = lst.channel_id AND m.ts >= lst.minute
                      AND m.ts < lst.minute + INTERVAL '1 minute'
                ) a ON true
                """, (rs, i) -> new LatestMinute(rs.getInt(1), rs.getString(2), ts(rs, 3), rs.getInt(4), rs.getInt(5),
                rs.getInt(6), dbl(rs, 7), dbl(rs, 8), dbl(rs, 9)), ints(equipmentIds));
    }

    /** Latest calc_value of each (unit, parameter) of the method. */
    public List<TimedValue> latestCalc(Collection<Integer> equipmentIds, int methodId, Collection<String> codes) {
        if (codes.isEmpty()) {
            return List.of();
        }
        return query("""
                SELECT ep.equipment_id, p.code, l.ts, l.value
                FROM equipment_parameter ep
                JOIN parameter p ON p.id = ep.parameter_id
                JOIN LATERAL (SELECT cv.ts, cv.value FROM calc_value cv
                              WHERE cv.equipment_parameter_id = ep.id AND cv.method_id = ?
                              ORDER BY cv.ts DESC LIMIT 1) l ON true
                WHERE ep.equipment_id = ANY(?) AND p.code = ANY(?) AND ep.is_active
                """, (rs, i) -> new TimedValue(rs.getInt(1), rs.getString(2), ts(rs, 3), rs.getDouble(4)),
                methodId, ints(equipmentIds), texts(codes));
    }

    /** ml_evidence rows of the latest evidence hour of each unit (several rows = several model versions). */
    public List<EvidenceRow> latestEvidence(Collection<Integer> equipmentIds) {
        return query("""
                SELECT ev.equipment_id, ev.hour_start, ev.model_version, ev.measured, ev.predicted, ev.e, ev.fit,
                       ev.level, ev.exceed_count, ev.window_size, ev.window_continuous
                FROM unnest(?::int[]) AS u(id)
                JOIN LATERAL (SELECT x.hour_start FROM ml_evidence x WHERE x.equipment_id = u.id
                              ORDER BY x.hour_start DESC LIMIT 1) mx ON true
                JOIN ml_evidence ev ON ev.equipment_id = u.id AND ev.hour_start = mx.hour_start
                ORDER BY ev.equipment_id, ev.ingested_at, ev.model_version
                """, MonitorRepository::evidence, ints(equipmentIds));
    }

    /** Mean of the per-minute means of valid TOP_OIL samples in each (unit, model hour) - the ML "measured". */
    public List<HourMean> topOilHourMeans(List<Integer> equipmentIds, List<Instant> hours) {
        if (equipmentIds.isEmpty()) {
            return List.of();
        }
        return query("""
                SELECT u.eq, u.h, avg(mm.v)
                FROM unnest(?::int[], ?::timestamptz[]) AS u(eq, h)
                JOIN equipment_parameter ep ON ep.equipment_id = u.eq AND ep.is_active
                JOIN parameter p ON p.id = ep.parameter_id AND p.code = 'TOP_OIL'
                JOIN channel c ON c.equipment_parameter_id = ep.id
                JOIN LATERAL (SELECT time_bucket(INTERVAL '1 minute', m.ts) AS mi, avg(m.value) AS v
                              FROM measurement m
                              WHERE m.channel_id = c.id AND m.ts >= u.h AND m.ts < u.h + INTERVAL '1 hour'
                                AND m.validity = 'valid' AND m.value IS NOT NULL
                              GROUP BY mi) mm ON true
                GROUP BY u.eq, u.h
                """, (rs, i) -> new HourMean(rs.getInt(1), ts(rs, 2), rs.getDouble(3)), ints(equipmentIds),
                times(hours));
    }

    /** All numeric parameter_value rows of the codes (effective-dated), ordered by valid_from, id. */
    public List<PassportRow> passport(Collection<Integer> equipmentIds, Collection<String> codes) {
        return query("""
                SELECT ep.equipment_id, p.code, pv.value_num, pv.valid_from, pv.valid_to, pv.source
                FROM parameter_value pv
                JOIN equipment_parameter ep ON ep.id = pv.equipment_parameter_id
                JOIN parameter p ON p.id = ep.parameter_id
                WHERE ep.equipment_id = ANY(?) AND p.code = ANY(?) AND pv.value_num IS NOT NULL
                ORDER BY pv.valid_from, pv.id
                """, (rs, i) -> new PassportRow(rs.getInt(1), rs.getString(2), rs.getDouble(3), ts(rs, 4), ts(rs, 5),
                rs.getString(6)), ints(equipmentIds), texts(codes));
    }

    /** Distinct ASU TP event ids per unit in [from, to). */
    public Map<Integer, Integer> eventCounts(Collection<Integer> equipmentIds, Instant from, Instant to) {
        Map<Integer, Integer> out = new HashMap<>();
        query("""
                SELECT ev.equipment_id, count(DISTINCT ev.id)
                FROM event ev
                WHERE ev.equipment_id = ANY(?) AND ev.ts >= ? AND ev.ts < ?
                GROUP BY ev.equipment_id
                """, (rs, i) -> out.put(rs.getInt(1), rs.getInt(2)), ints(equipmentIds), from, to);
        return out;
    }

    /**
     * Event-feed coverage per unit in [from, to): number of model minutes in which the ASU TP connection of the
     * unit's EVENT channel delivered at least one sample of this unit (collector heartbeat in model time).
     * Units without an EVENT channel are absent (no coverage).
     */
    public Map<Integer, Integer> eventCoverageMinutes(Collection<Integer> equipmentIds, Instant from, Instant to) {
        Map<Integer, Integer> out = new HashMap<>();
        query(HEARTBEAT + """
                SELECT hb.equipment_id, count(*)
                FROM hb
                CROSS JOIN generate_series(?::timestamptz, ?::timestamptz - INTERVAL '1 minute',
                                           INTERVAL '1 minute') AS g
                WHERE EXISTS (SELECT 1 FROM measurement m WHERE m.channel_id = ANY(hb.ids)
                              AND m.ts >= g AND m.ts < g + INTERVAL '1 minute')
                GROUP BY hb.equipment_id
                """, (rs, i) -> out.put(rs.getInt(1), rs.getInt(2)), ints(equipmentIds), from, to);
        return out;
    }

    /** Heartbeat channels: every channel of the unit on the connection of its active EVENT channel. */
    private static final String HEARTBEAT = """
            WITH evc AS (
                SELECT DISTINCT ep.equipment_id, c.connection_id
                FROM channel c
                JOIN equipment_parameter ep ON ep.id = c.equipment_parameter_id AND ep.is_active
                JOIN parameter p ON p.id = ep.parameter_id AND p.code = 'EVENT'
                WHERE ep.equipment_id = ANY(?)
            ), hb AS (
                SELECT evc.equipment_id, array_agg(c.id) AS ids
                FROM evc
                JOIN channel c ON c.connection_id = evc.connection_id
                JOIN equipment_parameter ep ON ep.id = c.equipment_parameter_id AND ep.equipment_id = evc.equipment_id
                GROUP BY evc.equipment_id
            )
            """;

    /** Open warning counts per unit (complete set, independent of any list limit). */
    public List<WarningCounts> warningCounts(Collection<Integer> equipmentIds) {
        return query("""
                SELECT w.equipment_id,
                       count(*) FILTER (WHERE w.status = 'active'),
                       count(*) FILTER (WHERE w.status = 'acknowledged'),
                       coalesce(max(w.level) FILTER (WHERE w.status = 'active'), 0)
                FROM warning w
                WHERE w.equipment_id = ANY(?) AND w.status IN ('active', 'acknowledged')
                GROUP BY w.equipment_id
                """, (rs, i) -> new WarningCounts(rs.getInt(1), rs.getInt(2), rs.getInt(3), rs.getInt(4)),
                ints(equipmentIds));
    }

    /** Savepoint around a statement whose failure must not abort the surrounding read transaction. */
    public void savepoint(String name) {
        jdbc.execute("SAVEPOINT " + name);
    }

    public void rollbackTo(String name) {
        jdbc.execute("ROLLBACK TO SAVEPOINT " + name);
    }

    public void release(String name) {
        jdbc.execute("RELEASE SAVEPOINT " + name);
    }

    // ------------------------------------------------------------------ context

    /** First / last sample per measured parameter code of one unit (all channels, EVENT included). */
    public Map<String, Span> measurementSpans(int equipmentId) {
        Map<String, Span> out = new HashMap<>();
        jdbc.query("""
                SELECT p.code, min(f.ts), max(l.ts)
                FROM channel c
                JOIN equipment_parameter ep ON ep.id = c.equipment_parameter_id AND ep.is_active
                JOIN parameter p ON p.id = ep.parameter_id
                JOIN LATERAL (SELECT m.ts FROM measurement m WHERE m.channel_id = c.id ORDER BY m.ts ASC LIMIT 1) f
                    ON true
                JOIN LATERAL (SELECT m.ts FROM measurement m WHERE m.channel_id = c.id ORDER BY m.ts DESC LIMIT 1) l
                    ON true
                WHERE ep.equipment_id = ?
                GROUP BY p.code
                """, (RowMapper<Object>) (rs, i) -> out.put(rs.getString(1), new Span(ts(rs, 2), ts(rs, 3))),
                equipmentId);
        return out;
    }

    /** First / last calc_value per parameter code of one unit for a method. */
    public Map<String, Span> calcSpans(int equipmentId, int methodId) {
        Map<String, Span> out = new HashMap<>();
        jdbc.query("""
                SELECT p.code, f.ts, l.ts
                FROM equipment_parameter ep
                JOIN parameter p ON p.id = ep.parameter_id
                JOIN LATERAL (SELECT cv.ts FROM calc_value cv WHERE cv.equipment_parameter_id = ep.id
                              AND cv.method_id = ? ORDER BY cv.ts ASC LIMIT 1) f ON true
                JOIN LATERAL (SELECT cv.ts FROM calc_value cv WHERE cv.equipment_parameter_id = ep.id
                              AND cv.method_id = ? ORDER BY cv.ts DESC LIMIT 1) l ON true
                WHERE ep.equipment_id = ? AND ep.is_active
                """, (RowMapper<Object>) (rs, i) -> out.put(rs.getString(1), new Span(ts(rs, 2), ts(rs, 3))),
                methodId, methodId, equipmentId);
        return out;
    }

    /** First / last evidence hour of one unit, or null. */
    public Span evidenceSpan(int equipmentId) {
        // aggregate without rows returns one row of NULLs; a null list element would break findFirst()
        return jdbc.query("SELECT min(hour_start), max(hour_start) FROM ml_evidence WHERE equipment_id = ?",
                        (rs, i) -> Optional.ofNullable(rs.getTimestamp(1) == null ? null : new Span(ts(rs, 1), ts(rs, 2))),
                        equipmentId)
                .stream().findFirst().flatMap(o -> o).orElse(null);
    }

    /** Evidence linked to warnings (warning.evidence_hour / evidence_model_version), keyed by warning id. */
    public Map<Long, EvidenceRow> warningEvidence(Collection<Long> warningIds) {
        Map<Long, EvidenceRow> out = new HashMap<>();
        if (warningIds.isEmpty()) {
            return out;
        }
        query("""
                SELECT w.id, ev.equipment_id, ev.hour_start, ev.model_version, ev.measured, ev.predicted, ev.e,
                       ev.fit, ev.level, ev.exceed_count, ev.window_size, ev.window_continuous
                FROM warning w
                JOIN ml_evidence ev ON ev.equipment_id = w.equipment_id AND ev.hour_start = w.evidence_hour
                                   AND ev.model_version = w.evidence_model_version
                WHERE w.id = ANY(?)
                """, (rs, i) -> out.put(rs.getLong(1), new EvidenceRow(rs.getInt(2), ts(rs, 3), rs.getString(4),
                dbl(rs, 5), dbl(rs, 6), dbl(rs, 7), dbl(rs, 8), integer(rs, 9), integer(rs, 10), integer(rs, 11),
                bool(rs, 12))), longs(warningIds));
        return out;
    }

    // ------------------------------------------------------------------ series

    private static final String PAIRS = """
            WITH pr AS (
                SELECT * FROM unnest(?::int[], ?::int[], ?::timestamptz[], ?::timestamptz[], ?::int[], ?::int[])
                    AS pr(pid, ep, f, t, step, rated_ep)
            )""";

    /**
     * Minute buckets of measured channels (or K = I_HV / RATED_CURRENT_HV effective at the minute when k is
     * true): per-minute classification first, then time_bucket(step, minute, origin = window start).
     */
    public List<MinuteBucket> measurementBuckets(List<Pair> pairs, boolean k) {
        if (pairs.isEmpty()) {
            return List.of();
        }
        String rated = k ? """
                , kd AS (
                    SELECT mins.*, r.rated FROM mins
                    LEFT JOIN LATERAL (SELECT pv.value_num AS rated FROM parameter_value pv
                                       WHERE pv.equipment_parameter_id = mins.rated_ep AND pv.value_num IS NOT NULL
                                         AND pv.valid_from <= mins.mi AND (pv.valid_to IS NULL OR pv.valid_to > mins.mi)
                                       ORDER BY pv.valid_from DESC, pv.id DESC LIMIT 1) r ON true
                )""" : ", kd AS (SELECT mins.*, 1::numeric AS rated FROM mins)";
        String sql = PAIRS + """
                , mins AS (
                    SELECT pr.pid, pr.f, pr.step, pr.rated_ep, time_bucket(INTERVAL '1 minute', m.ts) AS mi,
                           bool_or(m.validity = 'valid' AND m.value IS NOT NULL) AS hv,
                           bool_or(m.validity = 'restored' AND m.value IS NOT NULL) AS hr,
                           avg(m.value) FILTER (WHERE m.validity = 'valid' AND m.value IS NOT NULL) AS vmean,
                           (array_agg(m.value ORDER BY m.ts DESC)
                               FILTER (WHERE m.validity = 'valid' AND m.value IS NOT NULL))[1] AS vlast,
                           avg(m.value) FILTER (WHERE m.validity = 'restored' AND m.value IS NOT NULL) AS rmean,
                           (array_agg(m.value ORDER BY m.ts DESC)
                               FILTER (WHERE m.validity = 'restored' AND m.value IS NOT NULL))[1] AS rlast
                    FROM pr
                    JOIN channel c ON c.equipment_parameter_id = pr.ep
                    JOIN measurement m ON m.channel_id = c.id AND m.ts >= pr.f AND m.ts < pr.t
                    GROUP BY pr.pid, pr.f, pr.step, pr.rated_ep, mi
                )""" + rated + """
                SELECT pid, time_bucket(make_interval(secs => step), mi, origin => f) AS b,
                       count(*) FILTER (WHERE hv AND rated > 0) AS n_valid,
                       count(*) FILTER (WHERE NOT hv AND hr AND rated > 0) AS n_restored,
                       count(*) FILTER (WHERE NOT hv AND NOT hr) AS n_invalid,
                       count(*) FILTER (WHERE (hv OR hr) AND (rated IS NULL OR rated <= 0)) AS n_norated,
                       avg(vmean / rated) FILTER (WHERE hv AND rated > 0),
                       min(vmean / rated) FILTER (WHERE hv AND rated > 0),
                       max(vmean / rated) FILTER (WHERE hv AND rated > 0),
                       (array_agg(vlast / rated ORDER BY mi DESC) FILTER (WHERE hv AND rated > 0))[1],
                       avg(rmean / rated) FILTER (WHERE NOT hv AND hr AND rated > 0),
                       (array_agg(rlast / rated ORDER BY mi DESC) FILTER (WHERE NOT hv AND hr AND rated > 0))[1]
                FROM kd
                GROUP BY pid, b
                ORDER BY pid, b
                """;
        return query(sql, MonitorRepository::minuteBucket, pairArgs(pairs));
    }

    /** Number of value changes between consecutive valid samples, per bucket (step signals). */
    public List<CountBucket> changeCounts(List<Pair> pairs) {
        if (pairs.isEmpty()) {
            return List.of();
        }
        return query(PAIRS + """
                , s AS (
                    SELECT pr.pid, pr.f, pr.step, m.ts, m.value,
                           lag(m.value) OVER (PARTITION BY pr.pid ORDER BY m.ts) AS prev
                    FROM pr
                    JOIN channel c ON c.equipment_parameter_id = pr.ep
                    JOIN measurement m ON m.channel_id = c.id AND m.ts >= pr.f AND m.ts < pr.t
                    WHERE m.validity = 'valid' AND m.value IS NOT NULL
                )
                SELECT pid, time_bucket(make_interval(secs => step), ts, origin => f) AS b,
                       count(*) FILTER (WHERE prev IS NOT NULL AND value <> prev)
                FROM s
                GROUP BY pid, b
                """, (rs, i) -> new CountBucket(rs.getInt(1), ts(rs, 2), rs.getInt(3)), pairArgs(pairs));
    }

    /** Minute buckets of calc_value (thermal model: one row per computed minute, all valid). */
    public List<MinuteBucket> calcBuckets(List<Pair> pairs, int methodId) {
        if (pairs.isEmpty()) {
            return List.of();
        }
        Object[] args = pairArgs(pairs);
        Object[] all = new Object[args.length + 1];
        System.arraycopy(args, 0, all, 0, args.length);
        all[args.length] = methodId;
        return query(PAIRS + """
                SELECT pr.pid, time_bucket(make_interval(secs => pr.step), cv.ts, origin => pr.f) AS b,
                       count(*), 0, 0, 0, avg(cv.value), min(cv.value), max(cv.value),
                       (array_agg(cv.value ORDER BY cv.ts DESC))[1], NULL::numeric, NULL::numeric
                FROM pr
                JOIN calc_value cv ON cv.equipment_parameter_id = pr.ep AND cv.ts >= pr.f AND cv.ts < pr.t
                WHERE cv.method_id = ?
                GROUP BY pr.pid, b
                ORDER BY pr.pid, b
                """, MonitorRepository::minuteBucket, all);
    }

    /** Distinct event ids per bucket. */
    public List<CountBucket> eventBuckets(int equipmentId, List<Pair> pairs) {
        if (pairs.isEmpty()) {
            return List.of();
        }
        Object[] args = pairArgs(pairs);
        Object[] all = new Object[args.length + 1];
        System.arraycopy(args, 0, all, 0, args.length);
        all[args.length] = equipmentId;
        return query(PAIRS + """
                SELECT pr.pid, time_bucket(make_interval(secs => pr.step), ev.ts, origin => pr.f) AS b,
                       count(DISTINCT ev.id)
                FROM pr
                JOIN event ev ON ev.ts >= pr.f AND ev.ts < pr.t
                WHERE ev.equipment_id = ?
                GROUP BY pr.pid, b
                """, (rs, i) -> new CountBucket(rs.getInt(1), ts(rs, 2), rs.getInt(3)), all);
    }

    /** Event-feed coverage minutes per bucket (see {@link #eventCoverageMinutes}). */
    public List<CountBucket> eventCoverageBuckets(int equipmentId, List<Pair> pairs) {
        if (pairs.isEmpty()) {
            return List.of();
        }
        Object[] args = pairArgs(pairs);
        Object[] all = new Object[args.length + 1];
        all[0] = ints(List.of(equipmentId));
        System.arraycopy(args, 0, all, 1, args.length);
        return query(HEARTBEAT + PAIRS.replaceFirst("WITH", ",") + """
                SELECT pr.pid, time_bucket(make_interval(secs => pr.step), g, origin => pr.f) AS b, count(*)
                FROM pr
                CROSS JOIN hb
                CROSS JOIN LATERAL generate_series(pr.f, pr.t - INTERVAL '1 minute', INTERVAL '1 minute') AS g
                WHERE EXISTS (SELECT 1 FROM measurement m WHERE m.channel_id = ANY(hb.ids)
                              AND m.ts >= g AND m.ts < g + INTERVAL '1 minute')
                GROUP BY pr.pid, b
                """, (rs, i) -> new CountBucket(rs.getInt(1), ts(rs, 2), rs.getInt(3)), all);
    }

    /** ml_evidence rows of one unit in [from, to) (hour starts), ordered by hour, ingestion. */
    public List<EvidenceRow> evidence(int equipmentId, Instant from, Instant to) {
        return query("""
                SELECT equipment_id, hour_start, model_version, measured, predicted, e, fit, level, exceed_count,
                       window_size, window_continuous
                FROM ml_evidence
                WHERE equipment_id = ? AND hour_start >= ? AND hour_start < ?
                ORDER BY hour_start, ingested_at, model_version
                """, MonitorRepository::evidence, equipmentId, from, to);
    }

    /** calc_value rows of the ML method (ML_PREDICTED, ML_RESIDUAL_LEVEL) of one unit in [from, to). */
    public List<TimedValue> mlCalc(int equipmentId, int methodId, Instant from, Instant to) {
        return query("""
                SELECT ep.equipment_id, p.code, cv.ts, cv.value
                FROM equipment_parameter ep
                JOIN parameter p ON p.id = ep.parameter_id
                JOIN calc_value cv ON cv.equipment_parameter_id = ep.id
                WHERE ep.equipment_id = ? AND ep.is_active AND p.code IN ('ML_PREDICTED', 'ML_RESIDUAL_LEVEL')
                  AND cv.method_id = ? AND cv.ts >= ? AND cv.ts < ?
                ORDER BY cv.ts
                """, (rs, i) -> new TimedValue(rs.getInt(1), rs.getString(2), ts(rs, 3), rs.getDouble(4)),
                equipmentId, methodId, from, to);
    }

    // ------------------------------------------------------------------ helpers

    private static Object[] pairArgs(List<Pair> pairs) {
        Integer[] pid = new Integer[pairs.size()];
        Integer[] ep = new Integer[pairs.size()];
        Instant[] f = new Instant[pairs.size()];
        Instant[] t = new Instant[pairs.size()];
        Integer[] step = new Integer[pairs.size()];
        Integer[] rated = new Integer[pairs.size()];
        for (int i = 0; i < pairs.size(); i++) {
            Pair p = pairs.get(i);
            pid[i] = p.pid();
            ep[i] = p.equipmentParameterId();
            f[i] = p.from();
            t[i] = p.to();
            step[i] = p.step();
            rated[i] = p.ratedEp();
        }
        return new Object[]{pid, ep, f, t, step, rated};
    }

    // Array binds are declared as Object so that a single array argument is never spread into the varargs of query().
    private static Object ints(Collection<Integer> c) {
        return c.toArray(new Integer[0]);
    }

    private static Object longs(Collection<Long> c) {
        return c.toArray(new Long[0]);
    }

    private static Object texts(Collection<String> c) {
        return c.toArray(new String[0]);
    }

    private static Object times(Collection<Instant> c) {
        return c.toArray(new Instant[0]);
    }

    /** Query with java arrays bound as SQL arrays (int4, int8, text, timestamptz) and Instants as timestamps. */
    private <T> List<T> query(String sql, RowMapper<T> mapper, Object... args) {
        PreparedStatementCreator psc = con -> {
            PreparedStatement ps = con.prepareStatement(sql);
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, bind(con, args[i]));
            }
            return ps;
        };
        return jdbc.query(psc, mapper);
    }

    private static Object bind(Connection con, Object a) throws SQLException {
        if (a instanceof Instant t) {
            return Timestamp.from(t);
        }
        if (a instanceof Integer[] v) {
            return con.createArrayOf("integer", v);
        }
        if (a instanceof Long[] v) {
            return con.createArrayOf("bigint", v);
        }
        if (a instanceof String[] v) {
            return con.createArrayOf("text", v);
        }
        if (a instanceof Instant[] v) {
            Timestamp[] ts = new Timestamp[v.length];
            for (int i = 0; i < v.length; i++) {
                ts[i] = Timestamp.from(v[i]);
            }
            Array arr = con.createArrayOf("timestamptz", ts);
            return arr;
        }
        return a;
    }

    private static EvidenceRow evidence(ResultSet rs, int i) throws SQLException {
        return new EvidenceRow(rs.getInt(1), ts(rs, 2), rs.getString(3), dbl(rs, 4), dbl(rs, 5), dbl(rs, 6),
                dbl(rs, 7), integer(rs, 8), integer(rs, 9), integer(rs, 10), bool(rs, 11));
    }

    private static MinuteBucket minuteBucket(ResultSet rs, int i) throws SQLException {
        return new MinuteBucket(rs.getInt(1), ts(rs, 2), rs.getInt(3), rs.getInt(4), rs.getInt(5), rs.getInt(6),
                dbl(rs, 7), dbl(rs, 8), dbl(rs, 9), dbl(rs, 10), dbl(rs, 11), dbl(rs, 12));
    }

    private static Double dbl(ResultSet rs, int c) throws SQLException {
        Object o = rs.getObject(c);
        return o == null ? null : ((Number) o).doubleValue();
    }

    private static Integer integer(ResultSet rs, int c) throws SQLException {
        Object o = rs.getObject(c);
        return o == null ? null : ((Number) o).intValue();
    }

    private static Boolean bool(ResultSet rs, int c) throws SQLException {
        Object o = rs.getObject(c);
        return o == null ? null : (Boolean) o;
    }

    private static Instant ts(ResultSet rs, int c) throws SQLException {
        Timestamp t = rs.getTimestamp(c);
        return t == null ? null : t.toInstant();
    }
}
