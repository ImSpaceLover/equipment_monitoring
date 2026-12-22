package ru.electroshop.monitoring.diagnostics.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import ru.electroshop.monitoring.common.audit.AuditPublisher;
import ru.electroshop.monitoring.common.messages.AlertMessage;
import ru.electroshop.monitoring.diagnostics.domain.RuleSet;
import ru.electroshop.monitoring.diagnostics.domain.WarningLevelState;
import ru.electroshop.monitoring.diagnostics.domain.WarningLevelState.Transition;
import ru.electroshop.monitoring.diagnostics.dto.WarningDto;
import ru.electroshop.monitoring.diagnostics.entity.WarningEntity;
import ru.electroshop.monitoring.diagnostics.repository.KafkaPublisher;
import ru.electroshop.monitoring.diagnostics.repository.ReferenceRepository.EquipmentRow;
import ru.electroshop.monitoring.diagnostics.repository.WarningQueryRepository;
import ru.electroshop.monitoring.diagnostics.repository.WarningRepository;

import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Warning levels per (equipment, parameter) (docs/DESIGN.md section 7). Keeps the level state machines in memory
 * (restored from the open rows of table warning at startup), persists every change and publishes create/level
 * change/reset/ack to Kafka topic alerts and STOMP /topic/warnings.
 */
@Service
public class WarningService {
    private static final Logger log = LoggerFactory.getLogger(WarningService.class);
    static final List<String> OPEN = List.of("active", "acknowledged");

    /** ML result (ml_evidence key) that a warning evaluation is based on. */
    public record Evidence(Instant hour, String modelVersion) {
    }

    private static final class Tracked {
        WarningLevelState state = new WarningLevelState();
        Long warningId;
    }

    private final Map<String, Tracked> tracked = new HashMap<>();
    private final ReferenceDataService refs;
    private final WarningRepository warnings;
    private final WarningQueryRepository queries;
    private final KafkaPublisher kafka;
    private final WebSocketPublisher ws;
    private final Optional<AuditPublisher> audit;

    public WarningService(ReferenceDataService refs, WarningRepository warnings, WarningQueryRepository queries,
                          KafkaPublisher kafka, WebSocketPublisher ws, Optional<AuditPublisher> audit) {
        this.refs = refs;
        this.warnings = warnings;
        this.queries = queries;
        this.kafka = kafka;
        this.ws = ws;
        this.audit = audit;
    }

    /** Restores the state machines of the open warnings (status active/acknowledged). */
    public synchronized void restore() {
        tracked.clear();
        for (WarningEntity w : warnings.findByStatusInOrderByIdAsc(OPEN)) {
            if (w.getRuleId() == null) {
                continue;
            }
            var rule = refs.rule(w.getRuleId()).orElse(null);
            var eq = refs.equipment(w.getEquipmentId()).orElse(null);
            if (rule == null || eq == null) {
                continue;
            }
            RuleSet rs = refs.rules(eq.typeId(), rule.parameterCode()).orElse(null);
            if (rs == null) {
                continue;
            }
            int level = w.getLevel();
            Instant lastTrigger = w.getRaisedAt();
            if (w.getHoldUntil() != null) {
                Instant byHold = w.getHoldUntil().minus(rs.hold(level));
                if (byHold.isAfter(lastTrigger)) {
                    lastTrigger = byHold;
                }
            }
            Tracked t = new Tracked();
            t.state = WarningLevelState.restore(level, w.getRaisedAt(), w.getHoldUntil(), lastTrigger,
                    "acknowledged".equals(w.getStatus()));
            t.warningId = w.getId();
            tracked.put(key(eq.code(), rule.parameterCode()), t); // ordered by id: the latest row wins
        }
        log.info("Restored {} open warning state(s)", tracked.size());
    }

    /**
     * Evaluates the rules of the parameter for a value at model time ts.
     *
     * @param mlModelId active ML model (for ML_RESIDUAL_LEVEL: source 'ml'), null for source 'rule'
     */
    public synchronized void evaluate(EquipmentRow eq, String parameterCode, Double value, Instant ts,
                                      Integer mlModelId) {
        evaluate(eq, parameterCode, value, ts, mlModelId, null);
    }

    /**
     * As {@link #evaluate(EquipmentRow, String, Double, Instant, Integer)}; evidence (ML results only) is linked to
     * the warning when it is created or its level changes (warning.evidence_hour / evidence_model_version), so the
     * warning keeps the result that set its current level and never gets the evidence of a later hour copied in.
     */
    public synchronized void evaluate(EquipmentRow eq, String parameterCode, Double value, Instant ts,
                                      Integer mlModelId, Evidence evidence) {
        RuleSet rs = refs.rules(eq.typeId(), parameterCode).orElse(null);
        if (rs == null || rs.rules().isEmpty()) {
            return;
        }
        int l = rs.levelOf(value);
        String k = key(eq.code(), parameterCode);
        Tracked t = tracked.get(k);
        if (t == null) {
            if (l == 0) {
                return;
            }
            t = new Tracked();
            tracked.put(k, t);
        }
        List<Transition> transitions = t.state.update(l, ts, rs);
        for (Transition tr : transitions) {
            try {
                apply(tr, t, eq, rs, value, ts, mlModelId, evidence);
            } catch (Exception e) {
                log.error("Warning {} of {} {} not stored: {}", tr, eq.code(), parameterCode, e.getMessage(), e);
            }
        }
        if (!t.state.isOpen() && t.warningId == null) {
            tracked.remove(k);
        }
    }

    private void apply(Transition tr, Tracked t, EquipmentRow eq, RuleSet rs, Double value, Instant ts,
                       Integer mlModelId, Evidence evidence) {
        WarningLevelState s = t.state;
        switch (tr) {
            case RESET -> {
                if (t.warningId != null) {
                    warnings.findById(t.warningId).ifPresent(w -> {
                        w.setStatus("reset");
                        w.setResetAt(ts);
                        warnings.save(w);
                        publish(w.getId(), ts);
                    });
                }
                t.warningId = null;
            }
            case CREATED -> {
                WarningEntity w = new WarningEntity();
                w.setEquipmentId(eq.id());
                if (mlModelId != null) {
                    w.setSource("ml");
                    w.setMlModelId(mlModelId);
                } else {
                    w.setSource("rule");
                }
                w.setRuleId(rs.ruleOf(s.level()).map(RuleSet.LevelRule::ruleId).orElse(null));
                w.setLevel((short) s.level());
                w.setValue(value);
                w.setRaisedAt(ts);
                w.setHoldUntil(s.holdUntil());
                w.setStatus("active");
                if (evidence != null) {
                    w.setEvidenceHour(evidence.hour());
                    w.setEvidenceModelVersion(evidence.modelVersion());
                }
                w = warnings.save(w);
                t.warningId = w.getId();
                log.info("Warning {} created: {} {} level {} value {}", w.getId(), eq.code(), rs.parameterCode(),
                        s.level(), value);
                publish(w.getId(), ts);
            }
            case RAISED, LOWERED, HOLD_EXTENDED -> {
                if (t.warningId == null) {
                    return;
                }
                warnings.findById(t.warningId).ifPresent(w -> {
                    w.setLevel((short) s.level());
                    w.setRuleId(rs.ruleOf(s.level()).map(RuleSet.LevelRule::ruleId).orElse(w.getRuleId()));
                    w.setValue(value);
                    w.setHoldUntil(s.holdUntil());
                    if (mlModelId != null && "ml".equals(w.getSource())) {
                        w.setMlModelId(mlModelId);
                    }
                    if (tr != Transition.HOLD_EXTENDED) {
                        // the level changed: the result of this hour is now the basis of the warning (or unknown)
                        w.setEvidenceHour(evidence == null ? null : evidence.hour());
                        w.setEvidenceModelVersion(evidence == null ? null : evidence.modelVersion());
                    }
                    if (tr == Transition.RAISED) {
                        w.setStatus("active");
                        w.setAckAt(null);
                        w.setAckUserId(null);
                    }
                    warnings.save(w);
                    if (tr != Transition.HOLD_EXTENDED) {
                        log.info("Warning {} {}: level {}", w.getId(), tr, s.level());
                        publish(w.getId(), ts);
                    }
                });
            }
            case TRIGGERED -> {
                // lower level during the hold time: only the last trigger time changes (in memory)
            }
        }
    }

    /** POST /warnings/{id}/ack. */
    public synchronized WarningDto acknowledge(long id, Integer userId, String login, Integer expectedLevel) {
        WarningEntity w = warnings.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "warning " + id + " not found"));
        if ("reset".equals(w.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "warning " + id + " is already reset");
        }
        if (expectedLevel != null && expectedLevel.intValue() != w.getLevel()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "warning level changed");
        }
        if (!"acknowledged".equals(w.getStatus())) {
            w.setStatus("acknowledged");
            w.setAckUserId(userId);
            w.setAckAt(Instant.now());
            warnings.save(w);
            tracked.values().stream().filter(t -> Long.valueOf(id).equals(t.warningId))
                    .forEach(t -> t.state.acknowledge());
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("level", w.getLevel());
            details.put("equipmentId", refs.equipment(w.getEquipmentId()).map(EquipmentRow::code).orElse(null));
            audit.ifPresent(a -> a.publish(login, "WARNING_ACK", "warning", id, details));
            publish(id, Instant.now());
        }
        return queries.findById(id).orElseThrow();
    }

    /** Highest level of the active warnings of the equipment from memory. */
    public synchronized int currentLevel(String equipmentCode) {
        return tracked.entrySet().stream().filter(e -> e.getKey().startsWith(equipmentCode + "|"))
                .filter(e -> !e.getValue().state.acknowledged())
                .mapToInt(e -> e.getValue().state.level()).max().orElse(0);
    }

    private void publish(long warningId, Instant ts) {
        queries.findById(warningId).ifPresent(dto -> {
            kafka.alert(new AlertMessage(dto.id(), ts, dto.equipmentId(), dto.level(), dto.ruleCode(), dto.value(),
                    dto.setpoint(), dto.holdUntil(), dto.status()));
            ws.warning(dto);
        });
    }

    private static String key(String eq, String param) {
        return eq + "|" + param;
    }
}
