package ru.electroshop.monitoring.diagnostics.service;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import ru.electroshop.monitoring.common.messages.MlResidual;
import ru.electroshop.monitoring.common.messages.ThermalCalc;
import ru.electroshop.monitoring.common.model.ParameterCodes;
import ru.electroshop.monitoring.common.thermal.ThermalConstants;
import ru.electroshop.monitoring.common.thermal.ThermalModel;
import ru.electroshop.monitoring.diagnostics.domain.ExplainBuilder;
import ru.electroshop.monitoring.diagnostics.domain.StepDetail;
import ru.electroshop.monitoring.diagnostics.dto.DataExtentDto;
import ru.electroshop.monitoring.diagnostics.dto.EquipmentStateDto;
import ru.electroshop.monitoring.diagnostics.dto.ExplainDto;
import ru.electroshop.monitoring.diagnostics.dto.MlHistoryDto;
import ru.electroshop.monitoring.diagnostics.dto.ThermalHistoryDto;
import ru.electroshop.monitoring.diagnostics.entity.MethodEntity;
import ru.electroshop.monitoring.diagnostics.repository.CalcValueRepository;
import ru.electroshop.monitoring.diagnostics.repository.CalcValueRepository.SeriesPoint;
import ru.electroshop.monitoring.diagnostics.repository.CalcValueRepository.TimedValue;
import ru.electroshop.monitoring.diagnostics.repository.MethodRepository;
import ru.electroshop.monitoring.diagnostics.repository.ReferenceRepository.EquipmentRow;
import ru.electroshop.monitoring.diagnostics.repository.WarningQueryRepository;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/** Read side of the REST API: equipment cards, history series, explain. */
@Service
public class DiagnosticsQueryService {
    static final int MAX_POINTS = 2000;

    private final ReferenceDataService refs;
    private final ThermalService thermal;
    private final CalcValueRepository calcValues;
    private final WarningQueryRepository warningQueries;
    private final MethodRepository methods;

    public DiagnosticsQueryService(ReferenceDataService refs, ThermalService thermal, CalcValueRepository calcValues,
                                   WarningQueryRepository warningQueries, MethodRepository methods) {
        this.refs = refs;
        this.thermal = thermal;
        this.calcValues = calcValues;
        this.warningQueries = warningQueries;
        this.methods = methods;
    }

    // ------------------------------------------------------------------ cards

    public List<EquipmentStateDto> equipmentStates() {
        List<EquipmentStateDto> out = new ArrayList<>();
        for (EquipmentRow e : refs.thermalEquipment()) {
            out.add(state(e));
        }
        return out;
    }

    private EquipmentStateDto state(EquipmentRow e) {
        int level = warningQueries.maxActiveLevel(e.id());
        EquipmentStateDto.MlState ml = mlState(e);
        Optional<ThermalCalc> mem = thermal.latest(e.code());
        if (mem.isPresent()) {
            ThermalCalc t = mem.get();
            return new EquipmentStateDto(e.code(), e.name(), t.ts(), t.thetaO(), t.thetaOSource(), t.thetaH(), t.V(),
                    t.L(), t.remainingLifeH(), t.remainingLifePct(), t.k(), t.thetaA(), t.thetaOCalc(), level, ml);
        }
        int method = refs.thermalMethodId();
        Optional<TimedValue> th = calc(e, ParameterCodes.THETA_H, method, null);
        if (th.isEmpty()) {
            return new EquipmentStateDto(e.code(), e.name(), null, null, null, null, null, null, null, null, null,
                    null, null, level, ml);
        }
        Instant ts = th.get().ts();
        Double thetaOCalc = at(e, ParameterCodes.THETA_O_CALC, method, ts);
        Double measured = measuredMinute(e, ParameterCodes.TOP_OIL, ts);
        Double ambient = measuredMinute(e, ParameterCodes.AMBIENT, ts);
        Double iHv = measuredMinute(e, ParameterCodes.I_HV, ts);
        Double k = null;
        try {
            k = iHv == null ? null : iHv / refs.passport(e.code()).ratedCurrentHv();
        } catch (RuntimeException ignored) {
            // constants missing: k unknown
        }
        return new EquipmentStateDto(e.code(), e.name(), ts, measured != null ? measured : thetaOCalc,
                measured != null ? "measured" : "calculated", th.get().value(), at(e, ParameterCodes.V, method, ts),
                at(e, ParameterCodes.L, method, ts), at(e, ParameterCodes.REMAINING_LIFE, method, ts),
                at(e, ParameterCodes.REMAINING_LIFE_PCT, method, ts), k, ambient, thetaOCalc, level, ml);
    }

    private EquipmentStateDto.MlState mlState(EquipmentRow e) {
        var model = refs.activeMlModel(e.id());
        String version = model.map(m -> m.version()).orElse(null);
        Double fit = model.map(m -> m.fitThreshold()).orElse(null);
        Optional<MlResidual> mem = thermal.latestMl(e.code());
        if (mem.isPresent()) {
            MlResidual r = mem.get();
            return new EquipmentStateDto.MlState(r.ts(), r.E(), r.fit() != null ? r.fit() : fit, r.level(),
                    r.modelVersion() != null ? r.modelVersion() : version, r.predicted(), r.measured());
        }
        int method = refs.mlMethodId();
        Optional<TimedValue> pred = calc(e, ParameterCodes.ML_PREDICTED, method, null);
        if (pred.isEmpty()) {
            return new EquipmentStateDto.MlState(null, null, fit, null, version, null, null);
        }
        Instant ts = pred.get().ts();
        Double lvl = at(e, ParameterCodes.ML_RESIDUAL_LEVEL, method, ts);
        Double measured = refs.equipmentParameterId(e.code(), ParameterCodes.TOP_OIL)
                .flatMap(ep -> calcValues.measurementAverage(ep, ts, ts.plus(Duration.ofHours(1)))).orElse(null);
        Double eVal = measured == null ? null : measured - pred.get().value();
        return new EquipmentStateDto.MlState(ts, eVal, fit, lvl == null ? null : (int) Math.round(lvl), version,
                pred.get().value(), measured);
    }

    // ------------------------------------------------------------------ history

    public ThermalHistoryDto thermalHistory(String code, Instant from, Instant to, Integer hours) {
        EquipmentRow e = equipment(code);
        int method = refs.thermalMethodId();
        Instant[] range = range(e, ParameterCodes.THETA_H, method, from, to, hours == null ? 24 : hours);
        long bucket = bucketSeconds(range[0], range[1], 60);
        Map<Integer, String> calcEps = eps(e, ThermalService.THERMAL_PARAMS);
        Map<Integer, String> measEps = eps(e, List.of(ParameterCodes.TOP_OIL, ParameterCodes.AMBIENT,
                ParameterCodes.I_HV));
        TreeMap<Instant, Map<String, Double>> rows = new TreeMap<>();
        for (SeriesPoint p : calcValues.calcSeries(calcEps.keySet(), method, range[0], range[1], bucket)) {
            rows.computeIfAbsent(p.ts(), t -> new HashMap<>()).put(calcEps.get(p.equipmentParameterId()), p.value());
        }
        for (SeriesPoint p : calcValues.measurementSeries(measEps.keySet(), range[0], range[1], bucket)) {
            rows.computeIfAbsent(p.ts(), t -> new HashMap<>()).put(measEps.get(p.equipmentParameterId()), p.value());
        }
        List<ThermalHistoryDto.Point> points = new ArrayList<>(rows.size());
        rows.forEach((ts, m) -> points.add(new ThermalHistoryDto.Point(ts, m.get(ParameterCodes.THETA_H),
                m.get(ParameterCodes.THETA_O_CALC), m.get(ParameterCodes.V), m.get(ParameterCodes.L),
                m.get(ParameterCodes.REMAINING_LIFE), m.get(ParameterCodes.REMAINING_LIFE_PCT),
                m.get(ParameterCodes.TOP_OIL), m.get(ParameterCodes.AMBIENT), m.get(ParameterCodes.I_HV))));
        return new ThermalHistoryDto(code, range[0], range[1], bucket, points);
    }

    public MlHistoryDto mlHistory(String code, Instant from, Instant to, Integer hours) {
        EquipmentRow e = equipment(code);
        int method = refs.mlMethodId();
        Instant[] range = range(e, ParameterCodes.ML_PREDICTED, method, from, to, hours == null ? 24 : hours);
        long bucket = bucketSeconds(range[0], range[1], 3600);
        Map<Integer, String> predEps = eps(e, List.of(ParameterCodes.ML_PREDICTED));
        Map<Integer, String> levelEps = eps(e, List.of(ParameterCodes.ML_RESIDUAL_LEVEL));
        Map<Integer, String> measEps = eps(e, List.of(ParameterCodes.TOP_OIL));
        TreeMap<Instant, Map<String, Double>> rows = new TreeMap<>();
        for (SeriesPoint p : calcValues.calcSeries(predEps.keySet(), method, range[0], range[1], bucket)) {
            rows.computeIfAbsent(p.ts(), t -> new HashMap<>()).put(ParameterCodes.ML_PREDICTED, p.value());
        }
        // a bucket of several hours (long ranges) shows the highest level reached in it, not the average
        for (SeriesPoint p : calcValues.calcSeries(levelEps.keySet(), method, range[0], range[1], bucket, true)) {
            rows.computeIfAbsent(p.ts(), t -> new HashMap<>()).put(ParameterCodes.ML_RESIDUAL_LEVEL, p.value());
        }
        Instant measTo = range[1].plus(Duration.ofSeconds(bucket));
        Map<Instant, Double> measured = new HashMap<>();
        for (SeriesPoint p : calcValues.measurementSeries(measEps.keySet(), range[0], measTo, bucket)) {
            measured.put(p.ts(), p.value());
        }
        List<MlHistoryDto.Point> points = new ArrayList<>();
        rows.forEach((ts, m) -> {
            Double pred = m.get(ParameterCodes.ML_PREDICTED);
            Double meas = measured.get(ts);
            Double lvl = m.get(ParameterCodes.ML_RESIDUAL_LEVEL);
            points.add(new MlHistoryDto.Point(ts, pred, meas, pred != null && meas != null ? meas - pred : null,
                    lvl == null ? null : (int) Math.round(lvl)));
        });
        var model = refs.activeMlModel(e.id());
        return new MlHistoryDto(code, range[0], range[1], model.map(x -> x.version()).orElse(null),
                model.map(x -> x.fitThreshold()).orElse(null), points);
    }

    /** First/last model-time timestamps of the thermal calculation and of the ML rows of one unit. */
    public DataExtentDto extent(String code) {
        EquipmentRow e = equipment(code);
        Optional<Instant[]> thermalSpan = refs.equipmentParameterId(e.code(), ParameterCodes.THETA_H)
                .flatMap(ep -> calcValues.extent(ep, refs.thermalMethodId()));
        Optional<Instant[]> mlSpan = refs.equipmentParameterId(e.code(), ParameterCodes.ML_PREDICTED)
                .flatMap(ep -> calcValues.extent(ep, refs.mlMethodId()));
        return new DataExtentDto(e.code(), thermalSpan.map(x -> x[0]).orElse(null),
                thermalSpan.map(x -> x[1]).orElse(null), mlSpan.map(x -> x[0]).orElse(null),
                mlSpan.map(x -> x[1]).orElse(null));
    }

    /** [from, to]: explicit, or the last N model hours before the latest stored value (now() if none). */
    private Instant[] range(EquipmentRow e, String param, int method, Instant from, Instant to, int hours) {
        if (hours <= 0 || hours > 24 * 366) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "hours must be 1..8784");
        }
        if (to == null) {
            to = from != null ? from.plus(Duration.ofHours(hours))
                    : calc(e, param, method, null).map(TimedValue::ts).orElse(Instant.now());
        }
        if (from == null) {
            from = to.minus(Duration.ofHours(hours));
        }
        if (from.isAfter(to)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "from must be before to");
        }
        return new Instant[]{from, to};
    }

    static long bucketSeconds(Instant from, Instant to, long minBucket) {
        long seconds = Math.max(1, Duration.between(from, to).getSeconds());
        long b = (long) Math.ceil((double) seconds / MAX_POINTS);
        b = Math.max(minBucket, b);
        return (long) Math.ceil((double) b / minBucket) * minBucket;
    }

    // ------------------------------------------------------------------ explain

    public ExplainDto explain(String code, Instant ts) {
        EquipmentRow e = equipment(code);
        Instant minute = ts == null ? null : ts.truncatedTo(ChronoUnit.MINUTES);
        Map<String, Object> method = methodInfo();
        Optional<StepDetail> mem = thermal.stepDetail(code, minute);
        if (mem.isPresent() && (minute == null || mem.get().ts().equals(minute))) {
            return ExplainBuilder.build(mem.get(), "memory", method, null);
        }
        return recompute(e, minute, method);
    }

    /** Best-effort reconstruction of an older minute from calc_value and measurement rows. */
    private ExplainDto recompute(EquipmentRow e, Instant minute, Map<String, Object> method) {
        int m = refs.thermalMethodId();
        TimedValue th = calc(e, ParameterCodes.THETA_H, m, minute).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "no thermal calculation of " + e.code()
                        + (minute == null ? "" : " at or before " + minute)));
        Instant t = th.ts();
        ReferenceDataService.Passport p = refs.passport(e.code());
        ThermalConstants c = p.constants();
        List<String> notes = new ArrayList<>();
        notes.add("Reconstructed from stored values (the exact step is no longer kept in memory)");
        if (minute != null && !t.equals(minute)) {
            notes.add("No calculation at " + minute + ": the latest calculated minute before it is shown");
        }
        Double iHv = measuredMinute(e, ParameterCodes.I_HV, t);
        Double thetaA = measuredMinute(e, ParameterCodes.AMBIENT, t);
        Double topOil = measuredMinute(e, ParameterCodes.TOP_OIL, t);
        Double thetaOCalc = at(e, ParameterCodes.THETA_O_CALC, m, t);
        Instant prevTs = t.minus(Duration.ofMinutes(1));
        Double thetaOPrev = at(e, ParameterCodes.THETA_O_CALC, m, prevTs);
        Double lNow = at(e, ParameterCodes.L, m, t);
        Double lPrev = at(e, ParameterCodes.L, m, prevTs);
        Double v = at(e, ParameterCodes.V, m, t);
        Double rem = at(e, ParameterCodes.REMAINING_LIFE, m, t);
        Double pct = at(e, ParameterCodes.REMAINING_LIFE_PCT, m, t);
        if (iHv == null || thetaA == null) {
            notes.add("Measured I_HV/AMBIENT of the minute are not available: K and theta_a are back-calculated "
                    + "where possible");
        }
        double k = iHv != null ? iHv / p.ratedCurrentHv() : Double.NaN;
        double ta = thetaA != null ? thetaA : Double.NaN;
        ThermalModel model = new ThermalModel(c);
        double steady = Double.isNaN(k) ? Double.NaN : model.steadyTopOilRise(k);
        double ky = Math.pow(k, c.y());
        double dth1Prev = c.k21() * c.hGr() * ky;
        double dth2Prev = (c.k21() - 1) * c.hGr() * ky;
        notes.add("dth1/dth2 before the step are not stored: steady-state values at the minute's K are shown");
        double d1 = c.dt() / (c.k22() * c.tauW()) * (c.k21() * c.hGr() * ky - dth1Prev);
        double d2 = c.dt() / ((1 / c.k22()) * c.tauO()) * ((c.k21() - 1) * c.hGr() * ky - dth2Prev);
        double oCalc = thetaOCalc != null ? thetaOCalc : Double.NaN;
        double oPrev = thetaOPrev != null ? thetaOPrev : Double.NaN;
        if (thetaOPrev == null) {
            notes.add("theta_o of the previous minute is not stored");
        }
        double dThetaO = c.dt() / (c.k11() * c.tauO()) * (steady - (oPrev - ta));
        double thetaOUsed = topOil != null ? topOil : oCalc;
        double deltaH = th.value() - thetaOUsed;
        if (topOil != null) {
            notes.add("thetaOSource is derived from the stored measurements (valid TOP_OIL present)");
        }
        StepDetail d = new StepDetail(t, e.code(), iHv == null ? Double.NaN : iHv, p.ratedCurrentHv(), k, ta, topOil,
                topOil == null ? "NO_VALID_MEASUREMENT" : null, topOil != null ? "measured" : "calculated",
                oPrev, dth1Prev, dth2Prev, steady, dThetaO, d1, d2, oCalc, dth1Prev + d1, dth2Prev + d2, deltaH,
                thetaOUsed, th.value(), v != null ? v : ThermalModel.agingRate(th.value()),
                lPrev != null ? lPrev : Double.NaN, lNow != null ? lNow : Double.NaN,
                rem != null ? rem : Double.NaN, pct != null ? pct : Double.NaN, 0, false, true, c);
        return ExplainBuilder.build(d, "recomputed", method, notes);
    }

    private Map<String, Object> methodInfo() {
        Map<String, Object> method = new LinkedHashMap<>();
        Optional<MethodEntity> me = methods.findById(refs.thermalMethodId());
        method.put("code", ReferenceDataService.METHOD_THERMAL);
        me.ifPresent(x -> {
            method.put("name", x.getName());
            method.put("clause", x.getClause());
            method.put("version", x.getVersion());
        });
        return method;
    }

    // ------------------------------------------------------------------ helpers

    EquipmentRow equipment(String code) {
        return refs.equipment(code).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "equipment " + code + " not found"));
    }

    private Map<Integer, String> eps(EquipmentRow e, List<String> params) {
        Map<Integer, String> out = new HashMap<>();
        for (String p : params) {
            refs.equipmentParameterId(e.code(), p).ifPresent(id -> out.put(id, p));
        }
        return out;
    }

    private Optional<TimedValue> calc(EquipmentRow e, String param, int method, Instant ts) {
        return refs.equipmentParameterId(e.code(), param).flatMap(ep -> calcValues.valueAtOrBefore(ep, method, ts));
    }

    private Double at(EquipmentRow e, String param, int method, Instant ts) {
        return refs.equipmentParameterId(e.code(), param).flatMap(ep -> calcValues.valueAt(ep, method, ts))
                .orElse(null);
    }

    private Double measuredMinute(EquipmentRow e, String param, Instant minute) {
        return refs.equipmentParameterId(e.code(), param)
                .flatMap(ep -> calcValues.measurementAverage(ep, minute, minute.plus(Duration.ofMinutes(1))))
                .orElse(null);
    }
}
