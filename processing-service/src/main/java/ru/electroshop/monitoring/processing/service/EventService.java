package ru.electroshop.monitoring.processing.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import ru.electroshop.monitoring.processing.entity.Event;
import ru.electroshop.monitoring.processing.repository.EventRepository;
import ru.electroshop.monitoring.processing.repository.ProcessingQueries;
import ru.electroshop.monitoring.common.kafka.KafkaJson;
import ru.electroshop.monitoring.common.messages.TelemetryRaw;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * EVENT channel: the text is the event JSON {"type":"SHORT_CIRCUIT","ts":"...","current":19245.0,"durationS":0.3};
 * each value creates a row in table event (type by code, OTHER if unknown; value = current; record_path null).
 */
@Service
public class EventService {
    private static final Logger log = LoggerFactory.getLogger(EventService.class);
    private final EventRepository events;
    private final ReferenceCache refs;
    private final StorageHealth health;

    public EventService(EventRepository events, ReferenceCache refs, StorageHealth health) {
        this.events = events;
        this.refs = refs;
        this.health = health;
    }

    /** Parsed event: type code, model time, current (may be null). */
    public record ParsedEvent(String type, Instant ts, Double current) {
    }

    public static ParsedEvent parse(String text, Instant fallbackTs) {
        String type = "OTHER";
        Instant ts = fallbackTs;
        Double current = null;
        try {
            JsonNode n = KafkaJson.MAPPER.readTree(text);
            if (n.hasNonNull("type")) {
                type = n.get("type").asString();
            }
            if (n.hasNonNull("ts")) {
                try {
                    ts = Instant.parse(n.get("ts").asString());
                } catch (Exception ignored) {
                    // keep the message timestamp
                }
            }
            for (String f : new String[]{"current", "value", "I"}) {
                if (n.hasNonNull(f) && n.get(f).isNumber()) {
                    current = n.get(f).asDouble();
                    break;
                }
            }
        } catch (Exception e) {
            log.warn("Event text is not JSON, stored as OTHER: {}", text);
        }
        return new ParsedEvent(type, ts, current);
    }

    /** @return the event current (value for the measurement row) or null */
    public ParsedEvent store(TelemetryRaw raw) {
        ParsedEvent p = parse(raw.text(), raw.ts());
        ProcessingQueries.EquipmentRef eq = refs.equipment(raw.equipmentId());
        if (eq == null) {
            refs.reloadIfStale();
            eq = refs.equipment(raw.equipmentId());
        }
        if (eq == null) {
            log.warn("Event of unknown equipment {} ignored", raw.equipmentId());
            return p;
        }
        Integer typeId = refs.eventTypeId(p.type());
        if (typeId == null) {
            typeId = refs.eventTypeId("OTHER");
        }
        if (typeId == null) {
            log.warn("Event type {} unknown and no OTHER type, event ignored", p.type());
            return p;
        }
        Event e = new Event();
        e.setEquipmentId(eq.id());
        e.setEventTypeId(typeId);
        e.setTs(p.ts());
        e.setValue(p.current() != null ? BigDecimal.valueOf(p.current()) : null);
        try {
            e = events.save(e);
            log.info("Event {} stored: {} {} at {} (value {})", e.getId(), raw.equipmentId(), p.type(), p.ts(), p.current());
        } catch (Exception ex) {
            health.error("event", ex);
        }
        return p;
    }
}
