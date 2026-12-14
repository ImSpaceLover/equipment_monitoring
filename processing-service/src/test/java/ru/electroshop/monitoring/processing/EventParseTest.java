package ru.electroshop.monitoring.processing;

import org.junit.jupiter.api.Test;
import ru.electroshop.monitoring.processing.service.EventService;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class EventParseTest {
    @Test
    void parsesShortCircuit() {
        Instant fallback = Instant.parse("2026-07-10T07:00:00Z");
        EventService.ParsedEvent e = EventService.parse(
                "{\"type\":\"SHORT_CIRCUIT\",\"ts\":\"2026-07-10T06:30:00Z\",\"current\":19245.0,\"durationS\":0.3}",
                fallback);
        assertEquals("SHORT_CIRCUIT", e.type());
        assertEquals(Instant.parse("2026-07-10T06:30:00Z"), e.ts());
        assertEquals(19245.0, e.current());
    }

    @Test
    void notJsonIsOther() {
        Instant fallback = Instant.parse("2026-07-10T07:00:00Z");
        EventService.ParsedEvent e = EventService.parse("breaker tripped", fallback);
        assertEquals("OTHER", e.type());
        assertEquals(fallback, e.ts());
        assertNull(e.current());
    }
}
