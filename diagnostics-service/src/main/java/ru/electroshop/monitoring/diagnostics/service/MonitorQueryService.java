package ru.electroshop.monitoring.diagnostics.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import ru.electroshop.monitoring.common.model.ParameterCodes;
import ru.electroshop.monitoring.diagnostics.domain.MonitorQuality;
import ru.electroshop.monitoring.diagnostics.domain.MonitorSignal;
import ru.electroshop.monitoring.diagnostics.dto.MonitorContextDto;
import ru.electroshop.monitoring.diagnostics.dto.MonitorSeriesDto;
import ru.electroshop.monitoring.diagnostics.dto.MonitorSeriesRequest;
import ru.electroshop.monitoring.diagnostics.dto.MonitorSnapshotDto;
import ru.electroshop.monitoring.diagnostics.dto.MonitorValueDto;
import ru.electroshop.monitoring.diagnostics.dto.WarningDto;
import ru.electroshop.monitoring.diagnostics.repository.MonitorRepository;
import ru.electroshop.monitoring.diagnostics.repository.MonitorRepository.EvidenceRow;
import ru.electroshop.monitoring.diagnostics.repository.MonitorRepository.LatestMinute;
import ru.electroshop.monitoring.diagnostics.repository.MonitorRepository.MinuteBucket;
import ru.electroshop.monitoring.diagnostics.repository.MonitorRepository.Pair;
import ru.electroshop.monitoring.diagnostics.repository.MonitorRepository.PassportRow;
import ru.electroshop.monitoring.diagnostics.repository.MonitorRepository.Span;
import ru.electroshop.monitoring.diagnostics.repository.MonitorRepository.TimedValue;
import ru.electroshop.monitoring.diagnostics.repository.MonitorRepository.UnitRow;
import ru.electroshop.monitoring.diagnostics.repository.MonitorRepository.WarningCounts;
import ru.electroshop.monitoring.diagnostics.repository.WarningQueryRepository;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Read model of the engineer monitor (Cobalt API-01..03, DATA-01..04): fleet snapshot, selected-unit context and
 * batched trend series. Each call is one read-only REPEATABLE READ transaction, so rows, counts and the watermark of
 * a response come from one consistent view. Warning counts and each series source group run under a savepoint:
 * their failure is reported (warningsAvailable = false / per-series error) without discarding the rest.
 */
@Service
public class MonitorQueryService {
    private static final Logger log = LoggerFactory.getLogger(MonitorQueryService.class);
    public static final int DEFAULT_WARNING_LIMIT = 100;
    public static final int MAX_WARNING_LIMIT = 500;
    private static final Duration MINUTE = Duration.ofMinutes(1);
    private static final Duration HOUR = Duration.ofHours(1);

    private final MonitorRepository repo;
    private final WarningQueryRepository warningQueries;
    private final ReferenceDataService refs;
    private final AtomicLong revision = new AtomicLong();
    private final String revisionPrefix = Long.toString(System.currentTimeMillis(), 36);

    public MonitorQueryService(MonitorRepository repo, WarningQueryRepository warningQueries,
                               ReferenceDataService refs) {
        this.repo = repo;
        this.warningQueries = warningQueries;
        this.refs = refs;
    }

    // ================================================================== fields

    /** Parses ?fields=K1,K2 (empty = fixed columns only); unknown keys -> 400 unknown_key. */
    public static List<MonitorSignal> parseFields(String fields) {
        Set<MonitorSignal> out = new LinkedHashSet<>();
        if (fields == null || fields.isBlank()) {
            return List.of();
        }
        for (String raw : fields.split(",")) {
            String k = raw.trim();
            if (k.isEmpty()) {
                continue;
            }
            out.add(MonitorSignal.of(k).orElseThrow(() -> MonitorException.badRequest("unknown_key",
                    "Unknown key: " + (k.length() > 40 ? k.substring(0, 40) : k).replaceAll("[^A-Za-z0-9_\\-]", "?"),
                    "fields")));
        }
        return List.copyOf(out);
    }

    // ================================================================== snapshot

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public MonitorSnapshotDto snapshot(List<MonitorSignal> fields) {
        Instant serverTime = Instant.now();
        List<UnitRow> units = units();
        List<Integer> ids = units.stream().map(UnitRow::id).toList();
        Set<MonitorSignal> f = fields.isEmpty() ? EnumSet.noneOf(MonitorSignal.class) : EnumSet.copyOf(fields);

        Map<Integer, Map<String, LatestMinute>> latest = latestByUnit(ids);
        Map<Integer, Instant> lastSample = lastSample(latest);
        Instant modelTo = MonitorQuality.watermark(lastSample.values().stream().max(Comparator.naturalOrder())
                .orElse(null));
        Instant[] eventHour = MonitorQuality.lastCompletedHour(modelTo);

        Set<String> thermalCodes = new LinkedHashSet<>();
        for (MonitorSignal s : f) {
            if (s.store() == MonitorSignal.Store.THERMAL) {
                thermalCodes.add(s.parameterCode());
            }
        }
        if (f.contains(MonitorSignal.TOP_OIL)) {
            thermalCodes.add(ParameterCodes.THETA_O_CALC);
        }
        Map<Integer, Map<String, TimedValue>> thermal = byUnitCode(ids.isEmpty() ? List.of()
                : repo.latestCalc(ids, refs.thermalMethodId(), thermalCodes));

        boolean ml = f.stream().anyMatch(MonitorSignal::hourly);
        Map<Integer, MlHour> mlHours = ml && !ids.isEmpty() ? latestMlHours(ids, f.contains(MonitorSignal.E))
                : Map.of();

        Map<Integer, List<PassportRow>> passport = new HashMap<>();
        if ((f.contains(MonitorSignal.RATED_POWER_MVA) || f.contains(MonitorSignal.K)) && !ids.isEmpty()) {
            for (PassportRow p : repo.passport(ids, List.of(ParameterCodes.RATED_POWER_MVA,
                    ParameterCodes.RATED_CURRENT_HV))) {
                passport.computeIfAbsent(p.equipmentId(), k -> new ArrayList<>()).add(p);
            }
        }

        Map<Integer, Integer> events = Map.of();
        Map<Integer, Integer> coverage = Map.of();
        if (f.contains(MonitorSignal.EVENT_COUNT) && eventHour != null && !ids.isEmpty()) {
            events = repo.eventCounts(ids, eventHour[0], eventHour[1]);
            coverage = repo.eventCoverageMinutes(ids, eventHour[0], eventHour[1]);
        }

        Map<Integer, WarningCounts> counts = warningCounts(ids);

        List<MonitorSnapshotDto.Row> rows = new ArrayList<>(units.size());
        for (UnitRow u : units) {
            Map<String, MonitorValueDto> values = new LinkedHashMap<>();
            for (MonitorSignal s : fields) {
                values.put(s.name(), snapshotValue(s, modelTo, eventHour, latest.getOrDefault(u.id(), Map.of()),
                        thermal.getOrDefault(u.id(), Map.of()), mlHours.get(u.id()),
                        passport.getOrDefault(u.id(), List.of()), events.getOrDefault(u.id(), 0),
                        coverage.getOrDefault(u.id(), 0)));
            }
            WarningCounts wc = counts == null ? null : counts.get(u.id());
            rows.add(new MonitorSnapshotDto.Row(u.code(), u.name(), u.location(),
                    counts == null ? null : wc == null ? 0 : wc.active(),
                    counts == null ? null : wc == null ? 0 : wc.acknowledged(),
                    counts == null ? null : wc == null ? 0 : wc.maxActiveLevel(),
                    lastSample.get(u.id()), values));
        }
        return new MonitorSnapshotDto("snap-" + revisionPrefix + "-" + revision.incrementAndGet(), serverTime,
                modelTo, rows.size(), counts != null,
                eventHour == null ? null : new MonitorSnapshotDto.Interval(eventHour[0], eventHour[1]), rows);
    }

    private MonitorValueDto snapshotValue(MonitorSignal s, Instant modelTo, Instant[] eventHour,
                                          Map<String, LatestMinute> meas, Map<String, TimedValue> thermal,
                                          MlHour mlHour, List<PassportRow> passport, int events, int coverage) {
        if (s == MonitorSignal.RATED_POWER_MVA) {
            return passportValue(passport, ParameterCodes.RATED_POWER_MVA, modelTo != null ? modelTo : Instant.now());
        }
        if (modelTo == null) {
            // no watermark: current readings stay unavailable (history remains reachable through the extents)
            return MonitorValueDto.unavailable(s.source(), MonitorQuality.UNAVAILABLE, "no_data");
        }
        return switch (s.store()) {
            case MEASUREMENT -> s == MonitorSignal.TOP_OIL
                    ? topOil(meas.get(ParameterCodes.TOP_OIL), thermal.get(ParameterCodes.THETA_O_CALC), modelTo)
                    : measuredValue(s, meas.get(s.parameterCode()), modelTo);
            case THERMAL -> thermalValue(thermal.get(s.parameterCode()), modelTo);
            case DERIVED_K -> kValue(meas.get(ParameterCodes.I_HV), passport, modelTo);
            case ML -> mlValue(s, mlHour, modelTo);
            case EVENTS -> eventValue(eventHour, events, coverage);
            case PASSPORT -> passportValue(passport, s.parameterCode(), modelTo);
        };
    }

    static MonitorValueDto measuredValue(MonitorSignal s, LatestMinute lm, Instant modelTo) {
        if (lm == null) {
            return MonitorValueDto.unavailable(s.source(), MonitorQuality.MISSING, "no_measurement");
        }
        MonitorValueDto v = new MonitorValueDto();
        v.source = s.source();
        v.ts = lm.minute();
        v.stale = MonitorQuality.minuteStale(lm.minute(), modelTo);
        if (lm.valid() > 0) {
            Double x = s.stat() == MonitorSignal.Stat.LAST ? lm.lastValid() : lm.meanValid();
            v.value = s == MonitorSignal.FANS_ON ? (Object) (x != null && x >= 0.5) : x;
            v.quality = MonitorQuality.VALID;
        } else if (lm.restored() > 0) {
            v.value = s == MonitorSignal.FANS_ON ? (Object) (lm.meanRestored() != null && lm.meanRestored() >= 0.5)
                    : lm.meanRestored();
            v.quality = MonitorQuality.RESTORED;
            v.reason = "no_measurement";
        } else {
            v.quality = MonitorQuality.INVALID;
            v.reason = "invalid_measurement";
        }
        if (v.stale && v.reason == null) {
            v.reason = "stale";
        }
        return v;
    }

    /** TOP_OIL: the measured minute, or the thermal oil estimate when there is no valid newer measurement. */
    static MonitorValueDto topOil(LatestMinute lm, TimedValue calc, Instant modelTo) {
        boolean useCalc;
        if (calc == null) {
            useCalc = false;
        } else if (lm == null) {
            useCalc = true;
        } else if (lm.valid() > 0) {
            useCalc = calc.ts().isAfter(lm.minute()); // the oil channel stopped while the model goes on
        } else {
            useCalc = !calc.ts().isBefore(lm.minute()); // the latest oil minute is not valid
        }
        if (!useCalc) {
            return measuredValue(MonitorSignal.TOP_OIL, lm, modelTo);
        }
        MonitorValueDto v = new MonitorValueDto();
        v.value = calc.value();
        v.ts = calc.ts();
        v.source = "thermal";
        v.sourceKey = ParameterCodes.THETA_O_CALC;
        v.quality = MonitorQuality.VALID;
        v.reason = "no_measurement";
        v.stale = MonitorQuality.minuteStale(calc.ts(), modelTo);
        return v;
    }

    static MonitorValueDto thermalValue(TimedValue tv, Instant modelTo) {
        if (tv == null) {
            return MonitorValueDto.unavailable("thermal", MonitorQuality.MISSING, "not_computed");
        }
        MonitorValueDto v = new MonitorValueDto();
        v.value = tv.value();
        v.ts = tv.ts();
        v.source = "thermal";
        v.quality = MonitorQuality.VALID;
        v.stale = MonitorQuality.minuteStale(tv.ts(), modelTo);
        if (v.stale) {
            v.reason = "stale";
        }
        return v;
    }

    static MonitorValueDto kValue(LatestMinute iHv, List<PassportRow> passport, Instant modelTo) {
        if (iHv == null) {
            return MonitorValueDto.unavailable("derived", MonitorQuality.MISSING, "no_measurement");
        }
        MonitorValueDto v = new MonitorValueDto();
        v.source = "derived";
        v.ts = iHv.minute();
        v.stale = MonitorQuality.minuteStale(iHv.minute(), modelTo);
        Double rated = effective(passport, ParameterCodes.RATED_CURRENT_HV, iHv.minute())
                .map(PassportRow::value).orElse(null);
        if (iHv.valid() == 0 && iHv.restored() == 0) {
            v.quality = MonitorQuality.INVALID;
            v.reason = "invalid_measurement";
        } else if (rated == null || rated <= 0) {
            v.quality = MonitorQuality.MISSING;
            v.reason = "no_rated_current";
        } else if (iHv.valid() > 0) {
            v.value = iHv.meanValid() / rated;
            v.quality = MonitorQuality.VALID;
        } else {
            v.value = iHv.meanRestored() / rated;
            v.quality = MonitorQuality.RESTORED;
            v.reason = "no_measurement";
        }
        if (v.stale && v.reason == null) {
            v.reason = "stale";
        }
        return v;
    }

    static MonitorValueDto eventValue(Instant[] eventHour, int events, int coverageMinutes) {
        MonitorValueDto v = new MonitorValueDto();
        v.source = "asutp";
        v.ts = eventHour[0];
        v.to = eventHour[1];
        long expected = Duration.between(eventHour[0], eventHour[1]).toMinutes();
        if (coverageMinutes <= 0) {
            // no evidence that the event feed worked: unknown, never a fabricated zero
            v.quality = MonitorQuality.MISSING;
            v.reason = "no_event_coverage";
        } else {
            v.value = events;
            v.quality = coverageMinutes >= expected ? MonitorQuality.VALID : MonitorQuality.PARTIAL;
            v.reason = coverageMinutes >= expected ? null : "no_event_coverage";
        }
        return v;
    }

    static MonitorValueDto passportValue(List<PassportRow> passport, String code, Instant at) {
        Optional<PassportRow> p = effective(passport, code, at);
        if (p.isEmpty()) {
            return MonitorValueDto.unavailable("unknown", MonitorQuality.MISSING, "no_data");
        }
        MonitorValueDto v = new MonitorValueDto();
        v.value = p.get().value();
        v.source = p.get().source();
        v.quality = MonitorQuality.VALID;
        v.effectiveFrom = p.get().validFrom();
        return v;
    }

    /** Passport value effective at t: latest valid_from &lt;= t with valid_to null or &gt; t (rows ordered). */
    static Optional<PassportRow> effective(List<PassportRow> rows, String code, Instant t) {
        PassportRow found = null;
        for (PassportRow p : rows) {
            if (p.code().equals(code) && !p.validFrom().isAfter(t) && (p.validTo() == null || p.validTo().isAfter(t))) {
                found = p; // ordered by valid_from, id: the latest wins
            }
        }
        return Optional.ofNullable(found);
    }

    // ------------------------------------------------------------------ ML (snapshot)

    /** Resolved ML result of one model hour: evidence row, legacy calc values, or ambiguous versions. */
    record MlHour(Instant hour, EvidenceRow evidence, boolean ambiguous, Double legacyPredicted,
                  Double legacyLevel, Double measured) {
        boolean legacy() {
            return evidence == null && !ambiguous;
        }
    }

    private Map<Integer, MlHour> latestMlHours(List<Integer> ids, boolean needMeasured) {
        Map<Integer, Map<String, TimedValue>> calc = byUnitCode(repo.latestCalc(ids, refs.mlMethodId(),
                List.of(ParameterCodes.ML_PREDICTED, ParameterCodes.ML_RESIDUAL_LEVEL)));
        Map<Integer, List<EvidenceRow>> ev = new HashMap<>();
        for (EvidenceRow r : repo.latestEvidence(ids)) {
            ev.computeIfAbsent(r.equipmentId(), k -> new ArrayList<>()).add(r);
        }
        Map<Integer, MlHour> out = new HashMap<>();
        List<Integer> legacyIds = new ArrayList<>();
        List<Instant> legacyHours = new ArrayList<>();
        for (Integer id : ids) {
            Map<String, TimedValue> c = calc.getOrDefault(id, Map.of());
            TimedValue pred = c.get(ParameterCodes.ML_PREDICTED);
            TimedValue lvl = c.get(ParameterCodes.ML_RESIDUAL_LEVEL);
            List<EvidenceRow> evs = ev.getOrDefault(id, List.of());
            Instant h = null;
            for (Instant x : new Instant[]{pred == null ? null : pred.ts(), lvl == null ? null : lvl.ts(),
                    evs.isEmpty() ? null : evs.get(0).hour()}) {
                if (x != null && (h == null || x.isAfter(h))) {
                    h = x;
                }
            }
            if (h == null) {
                continue;
            }
            Instant hour = h;
            List<EvidenceRow> atHour = evs.stream().filter(r -> r.hour().equals(hour)).toList();
            Double calcPred = pred != null && pred.ts().equals(hour) ? pred.value() : null;
            Double calcLvl = lvl != null && lvl.ts().equals(hour) ? lvl.value() : null;
            MlHour m = resolve(hour, atHour, calcPred, calcLvl, null);
            out.put(id, m);
            if (m.legacy() && needMeasured) {
                legacyIds.add(id);
                legacyHours.add(hour);
            }
        }
        for (var hm : repo.topOilHourMeans(legacyIds, legacyHours)) {
            MlHour m = out.get(hm.equipmentId());
            if (m != null && m.hour().equals(hm.hour())) {
                out.put(hm.equipmentId(), new MlHour(m.hour(), null, false, m.legacyPredicted(), m.legacyLevel(),
                        hm.mean()));
            }
        }
        return out;
    }

    /**
     * One evidence row -> it; several (model versions) -> the one whose prediction was stored in calc_value (the
     * evaluation recorded for the hour), otherwise ambiguous; none -> legacy values from calc_value.
     */
    static MlHour resolve(Instant hour, List<EvidenceRow> rows, Double calcPredicted, Double calcLevel,
                          Double measured) {
        if (rows.size() == 1) {
            return new MlHour(hour, rows.get(0), false, null, null, null);
        }
        if (rows.size() > 1) {
            List<EvidenceRow> match = calcPredicted == null ? List.of() : rows.stream()
                    .filter(r -> r.predicted() != null && Math.abs(r.predicted() - calcPredicted) < 1e-9).toList();
            return match.size() == 1 ? new MlHour(hour, match.get(0), false, null, null, null)
                    : new MlHour(hour, null, true, null, null, null);
        }
        return new MlHour(hour, null, false, calcPredicted, calcLevel, measured);
    }

    /** Value of an ML key for one resolved hour (null if unknown). */
    static Double mlHourValue(MonitorSignal s, MlHour h) {
        if (h == null || h.ambiguous()) {
            return null;
        }
        EvidenceRow e = h.evidence();
        return switch (s) {
            case ML_PREDICTED -> e != null ? e.predicted() : h.legacyPredicted();
            case E -> e != null ? e.e() : h.measured() != null && h.legacyPredicted() != null
                    ? h.measured() - h.legacyPredicted() : null;
            case ML_RESIDUAL_LEVEL -> e != null ? toDouble(e.level()) : h.legacyLevel();
            case ML_EXCEED_HOURS -> e != null ? toDouble(e.exceedCount()) : null;
            default -> null;
        };
    }

    static MonitorValueDto mlValue(MonitorSignal s, MlHour h, Instant modelTo) {
        if (h == null) {
            return MonitorValueDto.unavailable("ml", MonitorQuality.MISSING, "ml_not_published");
        }
        MonitorValueDto v = new MonitorValueDto();
        v.source = "ml";
        v.ts = h.hour();
        v.to = h.hour().plus(HOUR);
        v.stale = MonitorQuality.hourStale(h.hour(), modelTo);
        if (h.ambiguous()) {
            v.quality = MonitorQuality.UNAVAILABLE;
            v.reason = "ml_mixed_versions";
            return v;
        }
        Double x = mlHourValue(s, h);
        if (h.evidence() != null) {
            v.modelVersion = h.evidence().modelVersion();
            if (s == MonitorSignal.ML_EXCEED_HOURS) {
                v.windowSize = h.evidence().windowSize();
                v.windowContinuous = h.evidence().windowContinuous();
            }
        } else {
            v.provenance = "legacy";
            if (s == MonitorSignal.E && x != null) {
                v.derived = true;
            }
        }
        if (x == null) {
            v.quality = s == MonitorSignal.ML_EXCEED_HOURS || h.evidence() != null ? MonitorQuality.UNAVAILABLE
                    : MonitorQuality.MISSING;
            v.reason = s == MonitorSignal.E && h.evidence() == null ? "no_measurement" : "no_data";
        } else {
            v.value = s == MonitorSignal.ML_RESIDUAL_LEVEL || s == MonitorSignal.ML_EXCEED_HOURS
                    ? (Object) (int) Math.round(x) : x;
            v.quality = MonitorQuality.VALID;
            if (v.stale) {
                v.reason = "stale";
            }
        }
        return v;
    }

    // ================================================================== context

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public MonitorContextDto context(String code, Integer limit, String cursor) {
        int lim = limit == null ? DEFAULT_WARNING_LIMIT : limit;
        if (lim < 1 || lim > MAX_WARNING_LIMIT) {
            throw MonitorException.badRequest("invalid_request", "limit must be 1.." + MAX_WARNING_LIMIT, "limit");
        }
        Cursor after = Cursor.decode(cursor);
        List<UnitRow> units = units();
        UnitRow u = unit(units, code);
        Map<Integer, Map<String, LatestMinute>> latest = latestByUnit(units.stream().map(UnitRow::id).toList());
        Map<Integer, Instant> lastSample = lastSample(latest);
        Instant modelTo = MonitorQuality.watermark(lastSample.values().stream().max(Comparator.naturalOrder())
                .orElse(null));

        List<PassportRow> passport = repo.passport(List.of(u.id()), List.of(ParameterCodes.RATED_POWER_MVA));
        MonitorValueDto rp = passportValue(passport, ParameterCodes.RATED_POWER_MVA,
                modelTo != null ? modelTo : Instant.now());
        MonitorContextDto.RatedPower ratedPower = new MonitorContextDto.RatedPower((Double) rp.value, "MVA",
                rp.value == null ? null : rp.source, rp.effectiveFrom);

        Map<String, MonitorContextDto.Extent> extents = extents(u.id());
        Map<String, Integer> cadence = new LinkedHashMap<>();
        for (MonitorSignal s : MonitorSignal.seriesKeys()) {
            cadence.put(s.name(), s.cadenceSeconds());
        }

        boolean available = true;
        Integer active = null;
        Integer acknowledged = null;
        List<WarningDto> page = List.of();
        Map<String, MonitorContextDto.Evidence> evidence = new LinkedHashMap<>();
        String next = null;
        repo.savepoint("monitor_warnings");
        try {
            WarningCounts wc = repo.warningCounts(List.of(u.id())).stream().findFirst().orElse(null);
            active = wc == null ? 0 : wc.active();
            acknowledged = wc == null ? 0 : wc.acknowledged();
            List<WarningDto> rows = warningQueries.findOpen(u.id(), after == null ? null : after.level(),
                    after == null ? null : after.raisedAt(), after == null ? null : after.id(), lim + 1);
            if (rows.size() > lim) {
                rows = rows.subList(0, lim);
                WarningDto last = rows.get(rows.size() - 1);
                next = new Cursor(last.level(), last.raisedAt(), last.id()).encode();
            }
            page = List.copyOf(rows);
            Map<Long, EvidenceRow> ev = repo.warningEvidence(page.stream().map(WarningDto::id).toList());
            for (WarningDto w : page) {
                EvidenceRow e = ev.get(w.id());
                if (e != null) {
                    evidence.put(String.valueOf(w.id()), new MonitorContextDto.Evidence(e.hour(), e.modelVersion(),
                            e.measured(), e.predicted(), e.e(), e.fit(), e.level(), e.exceedCount(), e.windowSize(),
                            e.windowContinuous()));
                }
            }
            repo.release("monitor_warnings");
        } catch (DataAccessException e) {
            log.warn("Monitor context of {}: warnings unavailable: {}", u.code(), e.getMessage());
            rollbackQuietly("monitor_warnings");
            available = false;
            active = null;
            acknowledged = null;
            page = List.of();
            evidence.clear();
            next = null;
        }
        return new MonitorContextDto(u.code(), u.name(), u.location(), ratedPower, modelTo, lastSample.get(u.id()),
                extents, cadence, available, active, acknowledged, page, evidence, next);
    }

    /** Per-key exclusive extents of one unit; null = no data. */
    Map<String, MonitorContextDto.Extent> extents(int equipmentId) {
        Map<String, Span> meas = repo.measurementSpans(equipmentId);
        Map<String, Span> thermal = repo.calcSpans(equipmentId, refs.thermalMethodId());
        Map<String, Span> mlCalc = repo.calcSpans(equipmentId, refs.mlMethodId());
        Span ev = repo.evidenceSpan(equipmentId);
        Map<String, MonitorContextDto.Extent> out = new LinkedHashMap<>();
        for (MonitorSignal s : MonitorSignal.seriesKeys()) {
            Span span = switch (s.store()) {
                case MEASUREMENT -> meas.get(s.parameterCode());
                case DERIVED_K -> meas.get(ParameterCodes.I_HV);
                case EVENTS -> union(meas.values().toArray(new Span[0]));
                case THERMAL -> thermal.get(s.parameterCode());
                case ML -> switch (s) {
                    case ML_EXCEED_HOURS -> ev;
                    case E -> union(ev, mlCalc.get(ParameterCodes.ML_PREDICTED));
                    default -> union(ev, mlCalc.get(s.parameterCode()));
                };
                case PASSPORT -> null;
            };
            out.put(s.name(), span == null ? null : new MonitorContextDto.Extent(
                    span.first().truncatedTo(s.hourly() ? ChronoUnit.HOURS : ChronoUnit.MINUTES),
                    span.last().truncatedTo(s.hourly() ? ChronoUnit.HOURS : ChronoUnit.MINUTES)
                            .plusSeconds(s.cadenceSeconds())));
        }
        return out;
    }

    private static Span union(Span... spans) {
        Instant first = null;
        Instant last = null;
        for (Span s : spans) {
            if (s == null || s.first() == null) {
                continue;
            }
            first = first == null || s.first().isBefore(first) ? s.first() : first;
            last = last == null || s.last().isAfter(last) ? s.last() : last;
        }
        return first == null ? null : new Span(first, last);
    }

    /** Opaque keyset cursor of the open-warning list: (level, raisedAt, id) of the last returned item. */
    record Cursor(int level, Instant raisedAt, long id) {
        String encode() {
            String raw = "v1|" + level + "|" + raisedAt.getEpochSecond() + "|" + raisedAt.getNano() + "|" + id;
            return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
        }

        static Cursor decode(String s) {
            if (s == null || s.isBlank()) {
                return null;
            }
            try {
                String[] p = new String(Base64.getUrlDecoder().decode(s), StandardCharsets.UTF_8).split("\\|");
                if (p.length != 5 || !"v1".equals(p[0])) {
                    throw new IllegalArgumentException();
                }
                return new Cursor(Integer.parseInt(p[1]), Instant.ofEpochSecond(Long.parseLong(p[2]),
                        Long.parseLong(p[3])), Long.parseLong(p[4]));
            } catch (RuntimeException e) {
                throw MonitorException.badRequest("invalid_cursor", "Cursor is not valid", "cursor");
            }
        }
    }

    // ================================================================== series

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public MonitorSeriesDto series(String code, MonitorSeriesRequest req) {
        List<SeriesPlanner.ParsedWindow> parsed = SeriesPlanner.parse(req);
        List<UnitRow> units = units();
        UnitRow u = unit(units, code);
        Map<Integer, Map<String, LatestMinute>> latest = latestByUnit(units.stream().map(UnitRow::id).toList());
        Instant modelTo = MonitorQuality.watermark(lastSample(latest).values().stream()
                .max(Comparator.naturalOrder()).orElse(null));
        Instant limitTo = modelTo;
        if (limitTo == null) {
            // historical archive without a watermark: its latest exclusive bound
            limitTo = extents(u.id()).values().stream().filter(x -> x != null).map(MonitorContextDto.Extent::to)
                    .max(Comparator.naturalOrder()).orElse(null);
        }
        SeriesPlanner.Plan plan = SeriesPlanner.plan(parsed, limitTo);

        // one (window, key) pair per output series, grouped by source
        List<SeriesSlot> slots = new ArrayList<>();
        List<Pair> measPairs = new ArrayList<>();
        List<Pair> stepPairs = new ArrayList<>();
        List<Pair> kPairs = new ArrayList<>();
        List<Pair> thermalPairs = new ArrayList<>();
        List<Pair> eventPairs = new ArrayList<>();
        List<SeriesSlot> mlSlots = new ArrayList<>();
        int ratedEp = refs.equipmentParameterId(u.code(), ParameterCodes.RATED_CURRENT_HV).orElse(0);
        for (SeriesPlanner.PlannedWindow w : plan.windows()) {
            for (Map.Entry<MonitorSignal, Integer> e : w.steps().entrySet()) {
                MonitorSignal s = e.getKey();
                int pid = slots.size();
                SeriesSlot slot = new SeriesSlot(pid, w, s, e.getValue());
                slots.add(slot);
                switch (s.store()) {
                    case MEASUREMENT -> refs.equipmentParameterId(u.code(), s.parameterCode()).ifPresent(ep -> {
                        Pair p = new Pair(pid, ep, w.from(), w.to(), slot.step(), 0);
                        measPairs.add(p);
                        if (s.kind() == MonitorSignal.Kind.STEP) {
                            stepPairs.add(p);
                        }
                    });
                    case DERIVED_K -> refs.equipmentParameterId(u.code(), ParameterCodes.I_HV).ifPresent(ep ->
                            kPairs.add(new Pair(pid, ep, w.from(), w.to(), slot.step(), ratedEp)));
                    case THERMAL -> refs.equipmentParameterId(u.code(), s.parameterCode()).ifPresent(ep ->
                            thermalPairs.add(new Pair(pid, ep, w.from(), w.to(), slot.step(), 0)));
                    case EVENTS -> eventPairs.add(new Pair(pid, 0, w.from(), w.to(), slot.step(), 0));
                    case ML -> mlSlots.add(slot);
                    case PASSPORT -> {
                    }
                }
            }
        }

        Map<Integer, Map<Instant, MinuteBucket>> minute = new HashMap<>();
        Map<Integer, Map<Instant, Integer>> changes = new HashMap<>();
        Map<Integer, Map<Instant, Integer>> eventCounts = new HashMap<>();
        Map<Integer, Map<Instant, Integer>> eventCoverage = new HashMap<>();
        Set<Integer> failed = new java.util.HashSet<>();
        guarded("monitor_meas", measPairs, failed, () -> {
            for (MinuteBucket b : repo.measurementBuckets(measPairs, false)) {
                minute.computeIfAbsent(b.pid(), k -> new HashMap<>()).put(b.bucket(), b);
            }
            for (var c : repo.changeCounts(stepPairs)) {
                changes.computeIfAbsent(c.pid(), k -> new HashMap<>()).put(c.bucket(), c.count());
            }
        });
        guarded("monitor_k", kPairs, failed, () -> {
            for (MinuteBucket b : repo.measurementBuckets(kPairs, true)) {
                minute.computeIfAbsent(b.pid(), k -> new HashMap<>()).put(b.bucket(), b);
            }
        });
        guarded("monitor_thermal", thermalPairs, failed, () -> {
            for (MinuteBucket b : repo.calcBuckets(thermalPairs, refs.thermalMethodId())) {
                minute.computeIfAbsent(b.pid(), k -> new HashMap<>()).put(b.bucket(), b);
            }
        });
        guarded("monitor_events", eventPairs, failed, () -> {
            for (var c : repo.eventBuckets(u.id(), eventPairs)) {
                eventCounts.computeIfAbsent(c.pid(), k -> new HashMap<>()).put(c.bucket(), c.count());
            }
            for (var c : repo.eventCoverageBuckets(u.id(), eventPairs)) {
                eventCoverage.computeIfAbsent(c.pid(), k -> new HashMap<>()).put(c.bucket(), c.count());
            }
        });
        Map<Instant, MlHour> mlHours = new HashMap<>();
        List<Pair> mlPairs = mlSlots.stream().map(s -> new Pair(s.pid(), 0, s.window().from(), s.window().to(),
                s.step(), 0)).toList();
        guarded("monitor_ml", mlPairs, failed, () -> mlHours.putAll(mlHours(u.id(), mlSlots,
                mlSlots.stream().anyMatch(s -> s.key() == MonitorSignal.E))));

        MonitorSeriesDto out = MonitorSeriesDto.empty(u.code());
        for (SeriesSlot slot : slots) {
            MonitorSignal s = slot.key();
            if (failed.contains(slot.pid())) {
                out.errors().add(new MonitorSeriesDto.SeriesError(slot.window().id(), s.name(), "unavailable", true));
                continue;
            }
            List<MonitorSeriesDto.Point> points = switch (s.store()) {
                case MEASUREMENT, DERIVED_K, THERMAL -> minutePoints(slot, minute.getOrDefault(slot.pid(), Map.of()),
                        changes.get(slot.pid()));
                case EVENTS -> eventPoints(slot, eventCounts.getOrDefault(slot.pid(), Map.of()),
                        eventCoverage.getOrDefault(slot.pid(), Map.of()));
                case ML -> mlPoints(slot, mlHours);
                case PASSPORT -> List.of();
            };
            String reason = null;
            if (points.stream().allMatch(MonitorQueryService::empty)) {
                points = List.of();
                reason = s == MonitorSignal.EVENT_COUNT ? "no_event_coverage" : "no_coverage";
            }
            out.series().add(new MonitorSeriesDto.Series(slot.window().id(), s.name(), s.unit(), s.source(),
                    s.stat().json(), slot.step(), slot.window().from(), slot.window().to(), points, reason));
        }
        return out;
    }

    /** One output series: window, key, step. */
    record SeriesSlot(int pid, SeriesPlanner.PlannedWindow window, MonitorSignal key, int step) {
    }

    private void guarded(String savepoint, List<Pair> pairs, Set<Integer> failed, Runnable work) {
        if (pairs.isEmpty()) {
            return;
        }
        repo.savepoint(savepoint);
        try {
            work.run();
            repo.release(savepoint);
        } catch (DataAccessException e) {
            log.warn("Monitor series group {} failed: {}", savepoint, e.getMessage());
            rollbackQuietly(savepoint);
            pairs.forEach(p -> failed.add(p.pid()));
        }
    }

    private static boolean empty(MonitorSeriesDto.Point p) {
        return p.valid == 0 && p.restored == 0 && p.invalid == 0 && p.value == null
                && !"no_rated_current".equals(p.reason) && !"ml_mixed_versions".equals(p.reason)
                && !"no_data".equals(p.reason);
    }

    /** Buckets of minute data from the window start: every bucket present, gaps as value null / missing. */
    static List<MonitorSeriesDto.Point> minutePoints(SeriesSlot slot, Map<Instant, MinuteBucket> buckets,
                                                     Map<Instant, Integer> changes) {
        MonitorSignal s = slot.key();
        Instant from = slot.window().from();
        Instant to = slot.window().to();
        List<MonitorSeriesDto.Point> out = new ArrayList<>();
        for (Instant b = from; b.isBefore(to); b = b.plusSeconds(slot.step())) {
            Instant end = b.plusSeconds(slot.step()).isAfter(to) ? to : b.plusSeconds(slot.step());
            MonitorSeriesDto.Point p = new MonitorSeriesDto.Point();
            p.ts = b;
            p.to = end;
            p.expected = (int) Duration.between(b, end).toMinutes();
            MinuteBucket mb = buckets.get(b);
            if (mb != null) {
                p.valid = mb.valid();
                p.restored = mb.restored();
                p.invalid = mb.invalid();
                if (mb.valid() > 0) {
                    if (s.stat() == MonitorSignal.Stat.LAST) {
                        p.value = stepValue(s, mb.last());
                    } else {
                        p.value = mb.mean();
                        p.min = mb.min();
                        p.max = mb.max();
                    }
                } else if (mb.restored() > 0) {
                    p.restoredValue = s.stat() == MonitorSignal.Stat.LAST ? stepValue(s, mb.restoredLast())
                            : mb.restoredMean();
                }
                if (mb.valid() == 0) {
                    p.reason = mb.noRated() > 0 && mb.restored() == 0 ? "no_rated_current"
                            : mb.invalid() > 0 && mb.restored() == 0 ? "invalid_measurement" : null;
                }
            }
            p.quality = MonitorQuality.classify(p.valid, p.expected, p.restored);
            if (s.kind() == MonitorSignal.Kind.STEP) {
                p.changeCount = changes == null ? 0 : changes.getOrDefault(b, 0);
            }
            out.add(p);
        }
        return out;
    }

    private static Double stepValue(MonitorSignal s, Double v) {
        if (v == null) {
            return null;
        }
        return s == MonitorSignal.FANS_ON ? (v >= 0.5 ? 1.0 : 0.0) : v;
    }

    /** EVENT_COUNT buckets: distinct events; null when the event feed has no coverage in the bucket. */
    static List<MonitorSeriesDto.Point> eventPoints(SeriesSlot slot, Map<Instant, Integer> counts,
                                                    Map<Instant, Integer> coverage) {
        Instant from = slot.window().from();
        Instant to = slot.window().to();
        List<MonitorSeriesDto.Point> out = new ArrayList<>();
        for (Instant b = from; b.isBefore(to); b = b.plusSeconds(slot.step())) {
            Instant end = b.plusSeconds(slot.step()).isAfter(to) ? to : b.plusSeconds(slot.step());
            MonitorSeriesDto.Point p = new MonitorSeriesDto.Point();
            p.ts = b;
            p.to = end;
            p.expected = (int) Duration.between(b, end).toMinutes();
            p.valid = coverage.getOrDefault(b, 0);
            if (p.valid == 0) {
                p.quality = MonitorQuality.MISSING;
                p.reason = "no_event_coverage";
            } else {
                p.value = (double) counts.getOrDefault(b, 0);
                p.quality = MonitorQuality.classify(p.valid, p.expected, 0);
                if (p.valid < p.expected) {
                    p.reason = "no_event_coverage";
                }
            }
            out.add(p);
        }
        return out;
    }

    // ------------------------------------------------------------------ ML (series)

    /** Resolved ML hours of the unit covering the hour-aligned span of all ML slots. */
    private Map<Instant, MlHour> mlHours(int equipmentId, List<SeriesSlot> slots, boolean needMeasured) {
        Instant lo = null;
        Instant hi = null;
        for (SeriesSlot s : slots) {
            Instant o = SeriesPlanner.hourOrigin(s.window().from());
            Instant end = o.plusSeconds(SeriesPlanner.hourlyBucketCount(s.window().from(), s.window().to(), s.step())
                    * s.step());
            lo = lo == null || o.isBefore(lo) ? o : lo;
            hi = hi == null || end.isAfter(hi) ? end : hi;
        }
        Map<Instant, List<EvidenceRow>> ev = new TreeMap<>();
        for (EvidenceRow r : repo.evidence(equipmentId, lo, hi)) {
            ev.computeIfAbsent(r.hour(), k -> new ArrayList<>()).add(r);
        }
        Map<Instant, Double> pred = new HashMap<>();
        Map<Instant, Double> lvl = new HashMap<>();
        for (TimedValue t : repo.mlCalc(equipmentId, refs.mlMethodId(), lo, hi)) {
            (ParameterCodes.ML_PREDICTED.equals(t.code()) ? pred : lvl).put(t.ts(), t.value());
        }
        Set<Instant> hours = new java.util.TreeSet<>(ev.keySet());
        hours.addAll(pred.keySet());
        hours.addAll(lvl.keySet());
        Map<Instant, MlHour> out = new HashMap<>();
        List<Instant> legacy = new ArrayList<>();
        for (Instant h : hours) {
            MlHour m = resolve(h, ev.getOrDefault(h, List.of()), pred.get(h), lvl.get(h), null);
            out.put(h, m);
            if (m.legacy() && m.legacyPredicted() != null) {
                legacy.add(h);
            }
        }
        if (needMeasured && !legacy.isEmpty()) {
            List<Integer> ids = new ArrayList<>(legacy.size());
            legacy.forEach(h -> ids.add(equipmentId));
            for (var hm : repo.topOilHourMeans(ids, legacy)) {
                MlHour m = out.get(hm.hour());
                out.put(hm.hour(), new MlHour(m.hour(), null, false, m.legacyPredicted(), m.legacyLevel(),
                        hm.mean()));
            }
        }
        return out;
    }

    /**
     * ML buckets on whole UTC hours (origin = hour of the window start, step &gt;= 1 h). A bucket reaching outside
     * the window is an edge and carries no value; a 1-hour bucket carries the individual evidence; a coarser
     * bucket spanning different model versions carries no statistic (mixedVersions).
     */
    static List<MonitorSeriesDto.Point> mlPoints(SeriesSlot slot, Map<Instant, MlHour> hours) {
        MonitorSignal s = slot.key();
        Instant from = slot.window().from();
        Instant to = slot.window().to();
        Instant origin = SeriesPlanner.hourOrigin(from);
        long n = SeriesPlanner.hourlyBucketCount(from, to, slot.step());
        int hoursPerBucket = slot.step() / MonitorSignal.HOUR;
        List<MonitorSeriesDto.Point> out = new ArrayList<>();
        for (long k = 0; k < n; k++) {
            Instant b = origin.plusSeconds(k * slot.step());
            Instant end = b.plusSeconds(slot.step());
            MonitorSeriesDto.Point p = new MonitorSeriesDto.Point();
            p.ts = b;
            p.to = end;
            p.expected = hoursPerBucket;
            boolean edge = b.isBefore(from) || end.isAfter(to);
            List<MlHour> inside = new ArrayList<>();
            for (int i = 0; i < hoursPerBucket; i++) {
                Instant h = b.plusSeconds((long) i * MonitorSignal.HOUR);
                MlHour m = hours.get(h);
                if (m != null && !h.isBefore(from) && !h.plus(HOUR).isAfter(to)) {
                    inside.add(m);
                }
            }
            List<MlHour> withValue = inside.stream().filter(m -> mlHourValue(s, m) != null).toList();
            p.valid = withValue.size();
            if (edge) {
                p.edge = true;
                p.quality = p.valid > 0 ? MonitorQuality.PARTIAL : MonitorQuality.MISSING;
                p.reason = "no_coverage";
                out.add(p);
                continue;
            }
            boolean ambiguous = inside.stream().anyMatch(MlHour::ambiguous);
            Set<String> versions = new LinkedHashSet<>();
            boolean anyLegacy = false;
            boolean anyEvidence = false;
            boolean derived = false;
            for (MlHour m : inside) {
                if (m.evidence() != null) {
                    versions.add(m.evidence().modelVersion());
                    anyEvidence = true;
                } else if (m.legacy()) {
                    anyLegacy = true;
                    derived |= s == MonitorSignal.E && mlHourValue(s, m) != null;
                }
            }
            if (ambiguous || versions.size() > 1) {
                p.valid = 0;
                p.quality = MonitorQuality.UNAVAILABLE;
                p.reason = "ml_mixed_versions";
                p.mixedVersions = true;
                p.modelVersion = "mixed";
                out.add(p);
                continue;
            }
            p.quality = MonitorQuality.classify(p.valid, p.expected, 0);
            if (!withValue.isEmpty()) {
                p.value = stat(s, withValue);
            }
            if (anyEvidence && anyLegacy) {
                p.provenance = "mixed";
            } else if (anyLegacy) {
                p.provenance = "legacy";
            }
            if (derived) {
                p.derived = true;
            }
            if (versions.size() == 1) {
                p.modelVersion = versions.iterator().next();
            }
            if (s.kind() == MonitorSignal.Kind.STEP) {
                int changes = 0;
                for (int i = 1; i < withValue.size(); i++) {
                    if (!mlHourValue(s, withValue.get(i)).equals(mlHourValue(s, withValue.get(i - 1)))) {
                        changes++;
                    }
                }
                p.changeCount = changes;
            }
            if (hoursPerBucket == 1 && inside.size() == 1) {
                MlHour m = inside.get(0);
                EvidenceRow e = m.evidence();
                if (e != null) {
                    p.fit = e.fit();
                    p.measured = e.measured();
                    p.predicted = e.predicted();
                    p.E = e.e();
                    p.level = e.level();
                    p.exceedCount = e.exceedCount();
                    p.windowSize = e.windowSize();
                    p.windowContinuous = e.windowContinuous();
                } else {
                    p.measured = m.measured();
                    p.predicted = m.legacyPredicted();
                    p.E = mlHourValue(MonitorSignal.E, m);
                    p.level = m.legacyLevel() == null ? null : (int) Math.round(m.legacyLevel());
                }
            }
            if (p.value == null && !inside.isEmpty()) {
                // the hour exists but this field is not known for it (e.g. no count before ml_evidence)
                p.quality = MonitorQuality.UNAVAILABLE;
                p.reason = "no_data";
            }
            out.add(p);
        }
        return out;
    }

    private static Double stat(MonitorSignal s, List<MlHour> hours) {
        List<Double> v = hours.stream().map(h -> mlHourValue(s, h)).toList();
        return switch (s.stat()) {
            case MEAN -> v.stream().mapToDouble(Double::doubleValue).average().orElse(Double.NaN);
            case MAX -> v.stream().mapToDouble(Double::doubleValue).max().orElse(Double.NaN);
            default -> v.get(v.size() - 1);
        };
    }

    // ================================================================== helpers

    private List<UnitRow> units() {
        List<UnitRow> u = new ArrayList<>(repo.units(ReferenceDataService.METHOD_THERMAL));
        u.sort(Comparator.comparing(UnitRow::code, MonitorQuality.NATURAL));
        return u;
    }

    private static UnitRow unit(List<UnitRow> units, String code) {
        return units.stream().filter(x -> x.code().equals(code)).findFirst().orElseThrow(() ->
                MonitorException.notFound("unknown_equipment", "Unknown equipment", "equipmentId"));
    }

    private Map<Integer, Map<String, LatestMinute>> latestByUnit(List<Integer> ids) {
        Map<Integer, Map<String, LatestMinute>> out = new HashMap<>();
        if (ids.isEmpty()) {
            return out;
        }
        for (LatestMinute lm : repo.latestMinutes(ids)) {
            out.computeIfAbsent(lm.equipmentId(), k -> new HashMap<>()).merge(lm.code(), lm,
                    (a, b) -> b.minute().isAfter(a.minute()) ? b : a);
        }
        return out;
    }

    private static Map<Integer, Instant> lastSample(Map<Integer, Map<String, LatestMinute>> latest) {
        Map<Integer, Instant> out = new HashMap<>();
        latest.forEach((id, m) -> m.values().stream().map(LatestMinute::minute).max(Comparator.naturalOrder())
                .ifPresent(t -> out.put(id, t)));
        return out;
    }

    private static Map<Integer, Map<String, TimedValue>> byUnitCode(Collection<TimedValue> values) {
        Map<Integer, Map<String, TimedValue>> out = new HashMap<>();
        for (TimedValue v : values) {
            out.computeIfAbsent(v.equipmentId(), k -> new HashMap<>()).merge(v.code(), v,
                    (a, b) -> b.ts().isAfter(a.ts()) ? b : a);
        }
        return out;
    }

    /** Open warning counts of all units, or null when they cannot be read (savepoint keeps the snapshot). */
    private Map<Integer, WarningCounts> warningCounts(List<Integer> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        repo.savepoint("monitor_warnings");
        try {
            Map<Integer, WarningCounts> out = new HashMap<>();
            for (WarningCounts c : repo.warningCounts(ids)) {
                out.put(c.equipmentId(), c);
            }
            repo.release("monitor_warnings");
            return out;
        } catch (DataAccessException e) {
            log.warn("Monitor snapshot: warning counts unavailable: {}", e.getMessage());
            rollbackQuietly("monitor_warnings");
            return null;
        }
    }

    private void rollbackQuietly(String savepoint) {
        try {
            repo.rollbackTo(savepoint);
        } catch (RuntimeException e) {
            log.debug("Rollback to savepoint {} failed: {}", savepoint, e.getMessage());
        }
    }

    private static Double toDouble(Integer i) {
        return i == null ? null : i.doubleValue();
    }
}
