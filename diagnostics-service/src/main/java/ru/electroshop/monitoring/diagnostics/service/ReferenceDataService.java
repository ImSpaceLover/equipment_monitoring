package ru.electroshop.monitoring.diagnostics.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import ru.electroshop.monitoring.common.model.ParameterCodes;
import ru.electroshop.monitoring.common.thermal.ThermalConstants;
import ru.electroshop.monitoring.diagnostics.domain.RuleSet;
import ru.electroshop.monitoring.diagnostics.repository.ReferenceRepository;
import ru.electroshop.monitoring.diagnostics.repository.ReferenceRepository.EquipmentRow;
import ru.electroshop.monitoring.diagnostics.repository.ReferenceRepository.ParameterRow;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Cached reference data (equipment, parameters, equipment_parameter ids, passport constants, rules, method ids).
 * Reloaded by {@link ThermalService#reloadReference()} periodically and after a rule update.
 */
@Service
public class ReferenceDataService {
    private static final Logger log = LoggerFactory.getLogger(ReferenceDataService.class);

    public static final String METHOD_THERMAL = "IEC60076_7_DIFF";
    public static final String METHOD_ML = "ML_TOPOIL";

    /** Passport constants of one transformer for the thermal calculation. */
    public record Passport(ThermalConstants constants, double ratedCurrentHv, double initialWearMin) {
    }

    private record Snapshot(Map<String, EquipmentRow> equipmentByCode, Map<Integer, EquipmentRow> equipmentById,
                            List<EquipmentRow> thermalEquipment, Map<String, ParameterRow> parameters,
                            Map<String, Integer> equipmentParameterIds, Map<String, Map<String, Double>> passport,
                            Map<String, RuleSet> rules, Map<Integer, ReferenceRepository.RuleRow> rulesById,
                            Integer thermalMethodId, Integer mlMethodId) {
    }

    private final ReferenceRepository repo;
    private volatile Snapshot snap;

    public ReferenceDataService(ReferenceRepository repo) {
        this.repo = repo;
    }

    /** Loads everything; throws if the database is not reachable. */
    public synchronized void reload() {
        Map<String, EquipmentRow> byCode = new LinkedHashMap<>();
        Map<Integer, EquipmentRow> byId = new HashMap<>();
        for (EquipmentRow e : repo.allEquipment()) {
            byCode.put(e.code(), e);
            byId.put(e.id(), e);
        }
        Map<String, ParameterRow> params = new HashMap<>();
        Map<Integer, String> paramCodeById = new HashMap<>();
        for (ParameterRow p : repo.parameters()) {
            params.put(p.code(), p);
            paramCodeById.put(p.id(), p.code());
        }
        Map<String, Integer> eps = new HashMap<>();
        for (var ep : repo.equipmentParameters()) {
            EquipmentRow e = byId.get(ep.equipmentId());
            if (e != null) {
                eps.put(key(e.code(), ep.parameterCode()), ep.id());
            }
        }
        Map<String, Map<String, Double>> passport = new HashMap<>();
        for (var pv : repo.currentPassportValues()) { // ordered by valid_from: the latest wins
            passport.computeIfAbsent(pv.equipmentCode(), k -> new HashMap<>()).put(pv.parameterCode(), pv.value());
        }
        Map<String, List<RuleSet.LevelRule>> ruleLists = new HashMap<>();
        Map<Integer, ReferenceRepository.RuleRow> rulesById = new HashMap<>();
        for (var r : repo.rules()) {
            rulesById.put(r.id(), r);
            ruleLists.computeIfAbsent(r.typeId() + "|" + r.parameterCode(), k -> new ArrayList<>())
                    .add(new RuleSet.LevelRule(r.id(), r.level(), r.comparison(), r.threshold(), r.holdHours(),
                            r.resetHours()));
        }
        Map<String, RuleSet> rules = new HashMap<>();
        ruleLists.forEach((k, v) -> rules.put(k, new RuleSet(k.substring(k.indexOf('|') + 1), v)));
        snap = new Snapshot(byCode, byId, repo.equipmentWithMethod(METHOD_THERMAL), params, eps, passport, rules,
                rulesById, repo.methodId(METHOD_THERMAL).orElse(null), repo.methodId(METHOD_ML).orElse(null));
        log.debug("Reference data loaded: {} equipment, {} rules", byCode.size(), rulesById.size());
    }

    private Snapshot s() {
        Snapshot x = snap;
        if (x == null) {
            reload();
            x = snap;
        }
        return x;
    }

    public Optional<EquipmentRow> equipment(String code) {
        return Optional.ofNullable(s().equipmentByCode().get(code));
    }

    public Optional<EquipmentRow> equipment(int id) {
        return Optional.ofNullable(s().equipmentById().get(id));
    }

    /** Equipment whose type applies the IEC 60076-7 method (the TSN). */
    public List<EquipmentRow> thermalEquipment() {
        return s().thermalEquipment();
    }

    public Optional<ParameterRow> parameter(String code) {
        return Optional.ofNullable(s().parameters().get(code));
    }

    public Optional<Integer> equipmentParameterId(String equipmentCode, String parameterCode) {
        return Optional.ofNullable(s().equipmentParameterIds().get(key(equipmentCode, parameterCode)));
    }

    public Optional<RuleSet> rules(int typeId, String parameterCode) {
        return Optional.ofNullable(s().rules().get(typeId + "|" + parameterCode));
    }

    public Optional<ReferenceRepository.RuleRow> rule(int ruleId) {
        return Optional.ofNullable(s().rulesById().get(ruleId));
    }

    public int thermalMethodId() {
        Integer id = s().thermalMethodId();
        if (id == null) {
            throw new IllegalStateException("method " + METHOD_THERMAL + " is missing in table method");
        }
        return id;
    }

    public int mlMethodId() {
        Integer id = s().mlMethodId();
        if (id == null) {
            throw new IllegalStateException("method " + METHOD_ML + " is missing in table method");
        }
        return id;
    }

    public Optional<ReferenceRepository.MlModelRow> activeMlModel(int equipmentId) {
        Integer m = s().mlMethodId();
        return m == null ? Optional.empty() : repo.activeMlModel(equipmentId, m);
    }

    public Optional<String> userLogin(Integer userId) {
        return repo.userLogin(userId);
    }

    /**
     * Passport constants of the equipment.
     *
     * @throws IllegalStateException if a constant is missing or dt &gt;= tau_w / 2
     */
    public Passport passport(String equipmentCode) {
        Map<String, Double> p = s().passport().getOrDefault(equipmentCode, Map.of());
        ThermalConstants c = new ThermalConstants(
                req(p, equipmentCode, ParameterCodes.R), req(p, equipmentCode, ParameterCodes.DELTA_THETA_OR),
                req(p, equipmentCode, ParameterCodes.H_GR), req(p, equipmentCode, ParameterCodes.X),
                req(p, equipmentCode, ParameterCodes.Y), req(p, equipmentCode, ParameterCodes.K11),
                req(p, equipmentCode, ParameterCodes.K21), req(p, equipmentCode, ParameterCodes.K22),
                req(p, equipmentCode, ParameterCodes.TAU_O), req(p, equipmentCode, ParameterCodes.TAU_W),
                req(p, equipmentCode, ParameterCodes.DT_MIN), req(p, equipmentCode, ParameterCodes.REFERENCE_LIFE_H));
        c.validate();
        return new Passport(c, req(p, equipmentCode, ParameterCodes.RATED_CURRENT_HV),
                p.getOrDefault(ParameterCodes.INITIAL_WEAR_MIN, 0.0));
    }

    private static double req(Map<String, Double> p, String eq, String code) {
        Double v = p.get(code);
        if (v == null) {
            throw new IllegalStateException("Passport constant " + code + " of " + eq
                    + " is missing in parameter_value");
        }
        return v;
    }

    private static String key(String eq, String param) {
        return eq + "|" + param;
    }
}
