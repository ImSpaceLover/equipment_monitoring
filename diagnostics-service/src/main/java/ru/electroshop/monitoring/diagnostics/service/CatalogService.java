package ru.electroshop.monitoring.diagnostics.service;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import ru.electroshop.monitoring.common.audit.AuditPublisher;
import ru.electroshop.monitoring.diagnostics.dto.MethodDto;
import ru.electroshop.monitoring.diagnostics.dto.RegulationDto;
import ru.electroshop.monitoring.diagnostics.dto.RuleDto;
import ru.electroshop.monitoring.diagnostics.dto.RuleUpdateRequest;
import ru.electroshop.monitoring.diagnostics.entity.RegulationEntity;
import ru.electroshop.monitoring.diagnostics.entity.RuleEntity;
import ru.electroshop.monitoring.diagnostics.repository.MethodRepository;
import ru.electroshop.monitoring.diagnostics.repository.ReferenceRepository;
import ru.electroshop.monitoring.diagnostics.repository.RegulationRepository;
import ru.electroshop.monitoring.diagnostics.repository.RuleRepository;
import ru.electroshop.monitoring.diagnostics.repository.TypeMethodRepository;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Owned reference tables: rule (warning set points), method, type_method, regulations. */
@Service
public class CatalogService {
    private final RuleRepository rules;
    private final MethodRepository methods;
    private final TypeMethodRepository typeMethods;
    private final RegulationRepository regulations;
    private final ReferenceRepository reference;
    private final ReferenceDataService refs;
    private final Optional<AuditPublisher> audit;

    public CatalogService(RuleRepository rules, MethodRepository methods, TypeMethodRepository typeMethods,
                          RegulationRepository regulations, ReferenceRepository reference,
                          ReferenceDataService refs, Optional<AuditPublisher> audit) {
        this.rules = rules;
        this.methods = methods;
        this.typeMethods = typeMethods;
        this.regulations = regulations;
        this.reference = reference;
        this.refs = refs;
        this.audit = audit;
    }

    public List<RuleDto> rules() {
        Map<Integer, ReferenceRepository.ParameterRow> params = new HashMap<>();
        reference.parameters().forEach(p -> params.put(p.id(), p));
        return rules.findAll().stream()
                .sorted(Comparator.comparing(RuleEntity::getParameterId).thenComparing(RuleEntity::getLevel)
                        .thenComparing(RuleEntity::getId))
                .map(r -> toDto(r, params.get(r.getParameterId()))).toList();
    }

    @Transactional
    public RuleDto updateRule(int id, RuleUpdateRequest req) {
        RuleEntity r = rules.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "rule " + id + " not found"));
        Map<String, Object> details = new LinkedHashMap<>();
        if (req.threshold() != null) {
            details.put("threshold", Map.of("old", r.getThreshold(), "new", req.threshold()));
            r.setThreshold(BigDecimal.valueOf(req.threshold()));
        }
        if (req.holdHours() != null) {
            details.put("holdHours", Map.of("old", r.getHoldHours(), "new", req.holdHours()));
            r.setHoldHours(BigDecimal.valueOf(req.holdHours()));
        }
        if (req.resetHours() != null) {
            details.put("resetHours", Map.of("old", r.getResetHours(), "new", req.resetHours()));
            r.setResetHours(BigDecimal.valueOf(req.resetHours()));
        }
        rules.saveAndFlush(r);
        audit.ifPresent(a -> a.publish("RULE_UPDATE", "rule", (long) id, details));
        refs.reload();
        ReferenceRepository.ParameterRow p = reference.parameters().stream()
                .filter(x -> x.id() == r.getParameterId()).findFirst().orElse(null);
        return toDto(r, p);
    }

    public List<MethodDto> methods() {
        Map<Integer, String> regCodes = new HashMap<>();
        regulations.findAll().forEach(g -> regCodes.put(g.getId(), g.getCode()));
        var links = typeMethods.findAll();
        return methods.findAll().stream().sorted(Comparator.comparing(m -> m.getId()))
                .map(m -> new MethodDto(m.getId(), m.getCode(), m.getName(), m.getRegulationId(),
                        m.getRegulationId() == null ? null : regCodes.get(m.getRegulationId()), m.getClause(),
                        m.getVersion(), links.stream().filter(l -> l.getMethodId().equals(m.getId()))
                        .map(l -> new MethodDto.TypeLink(l.getTypeId(), Boolean.TRUE.equals(l.getActive())))
                        .toList()))
                .toList();
    }

    public List<RegulationDto> regulations() {
        return regulations.findAll().stream().sorted(Comparator.comparing(RegulationEntity::getId))
                .map(g -> new RegulationDto(g.getId(), g.getCode(), g.getTitle(), g.getEdition(), g.getValidFrom()))
                .toList();
    }

    private static RuleDto toDto(RuleEntity r, ReferenceRepository.ParameterRow p) {
        return new RuleDto(r.getId(), r.getTypeId(), p == null ? null : p.code(), p == null ? null : p.name(),
                (int) r.getLevel(), r.getComparison(), r.getThreshold().doubleValue(), r.getHoldHours().doubleValue(),
                r.getResetHours().doubleValue(), r.getRegulationId(), r.getClause());
    }
}
