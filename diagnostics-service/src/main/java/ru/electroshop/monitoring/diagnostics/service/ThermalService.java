package ru.electroshop.monitoring.diagnostics.service;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import ru.electroshop.monitoring.common.messages.MlResidual;
import ru.electroshop.monitoring.common.messages.TelemetryValid;
import ru.electroshop.monitoring.common.messages.ThermalCalc;
import ru.electroshop.monitoring.common.model.ParameterCodes;
import ru.electroshop.monitoring.diagnostics.domain.MinuteAssembler;
import ru.electroshop.monitoring.diagnostics.domain.StepDetail;
import ru.electroshop.monitoring.diagnostics.domain.ThermalCalculator;
import ru.electroshop.monitoring.diagnostics.repository.CalcValueRepository;
import ru.electroshop.monitoring.diagnostics.repository.CalcValueRepository.CalcRow;
import ru.electroshop.monitoring.diagnostics.repository.KafkaPublisher;
import ru.electroshop.monitoring.diagnostics.repository.MlEvidenceRepository;
import ru.electroshop.monitoring.diagnostics.repository.ReferenceRepository.EquipmentRow;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * A31: IEC 60076-7 thermal calculation each model minute for each TSN (docs/DESIGN.md section 7), storage in
 * calc_value, thermal.calc + WebSocket publication, warning rule evaluation; ML residual handling.
 */
@Service
public class ThermalService {
    private static final Logger log = LoggerFactory.getLogger(ThermalService.class);

    static final List<String> THERMAL_PARAMS = List.of(ParameterCodes.THETA_H, ParameterCodes.THETA_O_CALC,
            ParameterCodes.V, ParameterCodes.L, ParameterCodes.REMAINING_LIFE, ParameterCodes.REMAINING_LIFE_PCT);

    /** Per-equipment state; all access synchronised on the instance. */
    static final class EquipmentState {
        final MinuteAssembler assembler = new MinuteAssembler();
        ThermalCalculator calculator;
        volatile ThermalCalc latest;
    }

    private final Map<String, EquipmentState> states = new ConcurrentHashMap<>();
    private final Map<String, MlResidual> latestMl = new ConcurrentHashMap<>();
    private final ReferenceDataService refs;
    private final CalcValueRepository calcValues;
    private final KafkaPublisher kafka;
    private final WebSocketPublisher ws;
    private final WarningService warnings;
    private final MlEvidenceRepository evidence;
    private final TransactionTemplate tx;
    private final int bufferMinutes;
    private final long idleFlushMillis;
    /** ML results whose calc_value + ml_evidence write failed (history incomplete; warnings still evaluated). */
    private final AtomicLong mlStoreFailures = new AtomicLong();

    public ThermalService(ReferenceDataService refs, CalcValueRepository calcValues, KafkaPublisher kafka,
                          WebSocketPublisher ws, WarningService warnings, MlEvidenceRepository evidence,
                          TransactionTemplate tx,
                          @Value("${diagnostics.explain-buffer-minutes:2880}") int bufferMinutes,
                          @Value("${diagnostics.idle-flush-ms:5000}") long idleFlushMillis) {
        this.refs = refs;
        this.calcValues = calcValues;
        this.kafka = kafka;
        this.ws = ws;
        this.warnings = warnings;
        this.evidence = evidence;
        this.tx = tx;
        this.bufferMinutes = bufferMinutes;
        this.idleFlushMillis = idleFlushMillis;
    }

    /** Loads reference data, validates the passport constants (dt &lt; tau_w/2) and restores open warnings. */
    @PostConstruct
    public void init() {
        refs.reload();
        for (EquipmentRow e : refs.thermalEquipment()) {
            try {
                ReferenceDataService.Passport p = refs.passport(e.code());
                log.info("Thermal model of {}: {} rated current {} A (dt={} < tau_w/2={} OK)", e.code(),
                        p.constants(), p.ratedCurrentHv(), p.constants().dt(), p.constants().tauW() / 2);
            } catch (RuntimeException ex) {
                log.error("!!! INVALID THERMAL MODEL CONSTANTS of {}: {} !!!", e.code(), ex.getMessage());
                throw ex;
            }
        }
        warnings.restore();
    }

    // ------------------------------------------------------------------ telemetry.valid

    public void onTelemetry(TelemetryValid m) {
        if (m.equipmentId() == null) {
            return;
        }
        ws.telemetry(m.equipmentId(), "telemetry", m);
        Optional<EquipmentRow> eq = thermalEquipment(m.equipmentId());
        if (eq.isEmpty()) {
            return;
        }
        EquipmentState st = states.computeIfAbsent(m.equipmentId(), k -> new EquipmentState());
        synchronized (st) {
            for (MinuteAssembler.MinuteInput in : st.assembler.accept(m)) {
                process(eq.get(), st, in);
            }
        }
    }

    /** Completes minutes that wait for a missing value when no data arrives any more. */
    @Scheduled(fixedDelayString = "${diagnostics.flush-check-ms:1000}")
    public void flushIdle() {
        states.forEach((code, st) -> {
            synchronized (st) {
                Optional<MinuteAssembler.MinuteInput> in = st.assembler.flushIfIdle(idleFlushMillis);
                if (in.isPresent()) {
                    thermalEquipment(code).ifPresent(eq -> process(eq, st, in.get()));
                }
            }
        });
    }

    /** Periodic reload of reference data and passport constants. */
    @Scheduled(initialDelayString = "${diagnostics.reload-ms:60000}", fixedDelayString = "${diagnostics.reload-ms:60000}")
    public void reloadReference() {
        try {
            refs.reload();
        } catch (Exception e) {
            log.warn("Reference data reload failed: {}", e.getMessage());
            return;
        }
        states.forEach((code, st) -> {
            synchronized (st) {
                if (st.calculator == null) {
                    return;
                }
                try {
                    ReferenceDataService.Passport p = refs.passport(code);
                    if (!p.constants().equals(st.calculator.constants())
                            || p.ratedCurrentHv() != st.calculator.ratedCurrent()) {
                        log.info("Passport constants of {} changed: {}", code, p.constants());
                    }
                    st.calculator.setConstants(p.constants(), p.ratedCurrentHv());
                } catch (RuntimeException ex) {
                    log.error("!!! INVALID THERMAL MODEL CONSTANTS of {}: {} (previous constants kept) !!!", code,
                            ex.getMessage());
                }
            }
        });
    }

    private void process(EquipmentRow eq, EquipmentState st, MinuteAssembler.MinuteInput in) {
        try {
            if (st.calculator == null) {
                st.calculator = newCalculator(eq);
            }
            Optional<StepDetail> od = st.calculator.compute(in);
            if (od.isEmpty()) {
                return;
            }
            StepDetail d = od.get();
            ThermalCalc tc = toMessage(d);
            st.latest = tc;
            if (d.stored()) {
                store(eq, d);
            }
            kafka.thermalCalc(tc);
            ws.telemetry(eq.code(), "thermal", tc);
            if (d.stored()) {
                warnings.evaluate(eq, ParameterCodes.THETA_H, d.thetaH(), d.ts(), null);
                warnings.evaluate(eq, ParameterCodes.TOP_OIL, d.thetaOUsed(), d.ts(), null);
                warnings.evaluate(eq, ParameterCodes.REMAINING_LIFE_PCT, d.remainingLifePct(), d.ts(), null);
            }
        } catch (Exception e) {
            log.error("Thermal calculation of {} at {} failed: {}", eq.code(), in.ts(), e.getMessage(), e);
        }
    }

    private ThermalCalculator newCalculator(EquipmentRow eq) {
        ReferenceDataService.Passport p = refs.passport(eq.code());
        int lEp = refs.equipmentParameterId(eq.code(), ParameterCodes.L)
                .orElseThrow(() -> new IllegalStateException("equipment_parameter L of " + eq.code() + " missing"));
        Optional<CalcValueRepository.TimedValue> lastL =
                calcValues.valueAtOrBefore(lEp, refs.thermalMethodId(), null);
        double l0 = lastL.map(CalcValueRepository.TimedValue::value).orElse(p.initialWearMin());
        log.info("Thermal calculation of {} starts with L = {} min ({})", eq.code(), l0,
                lastL.isPresent() ? "last stored value at " + lastL.get().ts() : "INITIAL_WEAR_MIN");
        return new ThermalCalculator(eq.code(), p.constants(), p.ratedCurrentHv(), l0,
                lastL.map(CalcValueRepository.TimedValue::ts).orElse(null), bufferMinutes);
    }

    private void store(EquipmentRow eq, StepDetail d) {
        int method = refs.thermalMethodId();
        double[] values = {d.thetaH(), d.thetaOCalc(), d.v(), d.l(), d.remainingLifeH(), d.remainingLifePct()};
        List<CalcRow> rows = new ArrayList<>(THERMAL_PARAMS.size());
        for (int i = 0; i < THERMAL_PARAMS.size(); i++) {
            int idx = i;
            refs.equipmentParameterId(eq.code(), THERMAL_PARAMS.get(i))
                    .ifPresent(ep -> rows.add(new CalcRow(ep, method, d.ts(), values[idx])));
        }
        calcValues.insertBatch(rows);
    }

    static ThermalCalc toMessage(StepDetail d) {
        return new ThermalCalc(d.ts(), d.equipmentId(), d.thetaOUsed(), d.thetaOSource(), d.thetaH(), d.v(), d.l(),
                d.remainingLifeH(), d.k(), d.thetaA(), d.thetaOCalc(), d.remainingLifePct());
    }

    // ------------------------------------------------------------------ ml.residual

    /**
     * Stores ML_PREDICTED / ML_RESIDUAL_LEVEL (calc_value) and the hourly evidence (ml_evidence) in one transaction
     * (both ON CONFLICT DO NOTHING: a Kafka replay adds no row), then evaluates the ML warning rules. A storage
     * failure is logged and counted but never blocks the warning evaluation; the warning is then not linked to
     * evidence (its history is incomplete rather than wrong).
     */
    public void onMlResidual(MlResidual r) {
        if (r.equipmentId() == null) {
            return;
        }
        ws.telemetry(r.equipmentId(), "ml", r);
        latestMl.put(r.equipmentId(), r);
        Optional<EquipmentRow> oeq = refs.equipment(r.equipmentId());
        if (oeq.isEmpty() || r.ts() == null) {
            return;
        }
        EquipmentRow eq = oeq.get();
        boolean evidenceKnown = false;
        try {
            int method = refs.mlMethodId();
            List<CalcRow> rows = new ArrayList<>(2);
            if (r.predicted() != null) {
                refs.equipmentParameterId(eq.code(), ParameterCodes.ML_PREDICTED)
                        .ifPresent(ep -> rows.add(new CalcRow(ep, method, r.ts(), r.predicted())));
            }
            if (r.level() != null) {
                refs.equipmentParameterId(eq.code(), ParameterCodes.ML_RESIDUAL_LEVEL)
                        .ifPresent(ep -> rows.add(new CalcRow(ep, method, r.ts(), r.level())));
            }
            Boolean stored = tx.execute(status -> {
                calcValues.insertBatch(rows);
                if (r.modelVersion() == null || r.modelVersion().isBlank()) {
                    return false;
                }
                evidence.insert(eq.id(), r); // false on replay: the row of the same hour and version exists
                return true;
            });
            evidenceKnown = Boolean.TRUE.equals(stored);
        } catch (Exception e) {
            long n = mlStoreFailures.incrementAndGet();
            log.error("ML residual of {} at {} not stored (calc_value + ml_evidence rolled back, {} failure(s) so "
                    + "far; ML history incomplete): {}", eq.code(), r.ts(), n, e.getMessage());
        }
        if (r.level() != null) {
            Integer modelId = null;
            try {
                modelId = refs.activeMlModel(eq.id()).map(m -> m.id()).orElse(null);
            } catch (Exception e) {
                log.warn("Active ML model of {} not read: {}", eq.code(), e.getMessage());
            }
            WarningService.Evidence ev = evidenceKnown ? new WarningService.Evidence(r.ts(), r.modelVersion()) : null;
            warnings.evaluate(eq, ParameterCodes.ML_RESIDUAL_LEVEL, r.level().doubleValue(), r.ts(), modelId, ev);
        }
    }

    /** Number of ML results whose storage failed since start (flag of incomplete ML history). */
    public long mlStoreFailures() {
        return mlStoreFailures.get();
    }

    // ------------------------------------------------------------------ queries

    public Optional<ThermalCalc> latest(String equipmentCode) {
        EquipmentState st = states.get(equipmentCode);
        return st == null ? Optional.empty() : Optional.ofNullable(st.latest);
    }

    public Optional<MlResidual> latestMl(String equipmentCode) {
        return Optional.ofNullable(latestMl.get(equipmentCode));
    }

    /** Step detail at ts (null = latest) from the in-memory ring buffer. */
    public Optional<StepDetail> stepDetail(String equipmentCode, Instant ts) {
        EquipmentState st = states.get(equipmentCode);
        if (st == null) {
            return Optional.empty();
        }
        synchronized (st) {
            if (st.calculator == null) {
                return Optional.empty();
            }
            return ts == null ? st.calculator.latest() : st.calculator.find(ts);
        }
    }

    private Optional<EquipmentRow> thermalEquipment(String code) {
        return refs.thermalEquipment().stream().filter(e -> e.code().equals(code)).findFirst();
    }
}
