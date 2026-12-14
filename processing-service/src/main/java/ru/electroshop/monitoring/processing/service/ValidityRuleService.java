package ru.electroshop.monitoring.processing.service;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.electroshop.monitoring.processing.dto.ValidityRuleDto;
import ru.electroshop.monitoring.processing.dto.ValidityRuleUpdate;
import ru.electroshop.monitoring.processing.entity.ValidityRule;
import ru.electroshop.monitoring.processing.repository.ProcessingQueries;
import ru.electroshop.monitoring.processing.repository.ValidityRuleRepository;
import ru.electroshop.monitoring.common.audit.AuditPublisher;

import java.util.HashMap;
import java.util.Map;

@Service
public class ValidityRuleService {
    private final ValidityRuleRepository repo;
    private final ProcessingQueries queries;
    private final ReferenceCache refs;
    private final ObjectProvider<AuditPublisher> audit;

    public ValidityRuleService(ValidityRuleRepository repo, ProcessingQueries queries, ReferenceCache refs,
                               ObjectProvider<AuditPublisher> audit) {
        this.repo = repo;
        this.queries = queries;
        this.refs = refs;
        this.audit = audit;
    }

    @Transactional
    public ValidityRuleDto update(int id, ValidityRuleUpdate u) {
        ValidityRule r = repo.findById(id).orElseThrow(() -> new NotFoundException("Правило " + id + " не найдено"));
        if (u.minValue() != null && u.maxValue() != null && u.minValue().compareTo(u.maxValue()) > 0) {
            throw new IllegalArgumentException("minValue больше maxValue");
        }
        Map<String, Object> details = new HashMap<>();
        details.put("old", limits(r));
        r.setMinValue(u.minValue());
        r.setMaxValue(u.maxValue());
        r.setMaxRatePerMin(u.maxRatePerMin());
        r.setStuckHours(u.stuckHours());
        repo.saveAndFlush(r);
        details.put("new", limits(r));
        AuditPublisher a = audit.getIfAvailable();
        if (a != null) {
            a.publish("UPDATE", "validity_rule", (long) id, details);
        }
        refs.reload();
        return queries.validityRule(id);
    }

    private static Map<String, Object> limits(ValidityRule r) {
        Map<String, Object> m = new HashMap<>();
        m.put("minValue", r.getMinValue());
        m.put("maxValue", r.getMaxValue());
        m.put("maxRatePerMin", r.getMaxRatePerMin());
        m.put("stuckHours", r.getStuckHours());
        return m;
    }
}
