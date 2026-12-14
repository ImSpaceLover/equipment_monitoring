package ru.electroshop.monitoring.processing.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import ru.electroshop.monitoring.processing.repository.ProcessingQueries;

import java.util.HashMap;
import java.util.Map;

/** Cached reference data: channels, equipment, validity rules, reasons, event types (reloaded every minute). */
@Service
public class ReferenceCache {
    private static final Logger log = LoggerFactory.getLogger(ReferenceCache.class);
    private final ProcessingQueries queries;

    private volatile Map<Integer, ProcessingQueries.ChannelRef> channels = Map.of();
    private volatile Map<String, ProcessingQueries.EquipmentRef> equipment = Map.of();
    private volatile Map<String, ValidityChecker.Rule> rules = Map.of();
    private volatile Map<String, Integer> reasons = Map.of();
    private volatile Map<String, Integer> eventTypes = Map.of();
    private volatile long lastReload;

    public ReferenceCache(ProcessingQueries queries) {
        this.queries = queries;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void init() {
        reload();
    }

    @Scheduled(fixedDelayString = "${processing.reference-reload-ms:60000}", initialDelayString = "${processing.reference-reload-ms:60000}")
    public void reload() {
        try {
            Map<Integer, ProcessingQueries.ChannelRef> ch = new HashMap<>();
            queries.channels().forEach(c -> ch.put(c.channelId(), c));
            Map<String, ProcessingQueries.EquipmentRef> eq = new HashMap<>();
            queries.equipment().forEach(e -> eq.put(e.code(), e));
            rules = queries.validityRules();
            reasons = queries.codeIds("invalid_reason");
            eventTypes = queries.codeIds("event_type");
            channels = ch;
            equipment = eq;
            lastReload = System.currentTimeMillis();
            log.debug("Reference data reloaded: {} channels, {} rules", ch.size(), rules.size());
        } catch (Exception e) {
            log.warn("Reference data not reloaded: {}", e.toString());
        }
    }

    /** Reloads at most every 10 s (used when an unknown channel appears). */
    public void reloadIfStale() {
        if (System.currentTimeMillis() - lastReload > 10_000) {
            reload();
        }
    }

    public ProcessingQueries.ChannelRef channel(int id) {
        return channels.get(id);
    }

    public ProcessingQueries.EquipmentRef equipment(String code) {
        return equipment.get(code);
    }

    public ValidityChecker.Rule rule(String equipmentCode, String parameterCode) {
        ProcessingQueries.EquipmentRef e = equipment.get(equipmentCode);
        if (e == null) {
            return ValidityChecker.Rule.NONE;
        }
        return rules.getOrDefault(e.typeId() + ":" + parameterCode, ValidityChecker.Rule.NONE);
    }

    public Integer reasonId(String code) {
        return code == null ? null : reasons.get(code);
    }

    public Integer eventTypeId(String code) {
        return code == null ? null : eventTypes.get(code);
    }

    public boolean isLoaded() {
        return lastReload > 0;
    }
}
