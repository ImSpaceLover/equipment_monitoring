package ru.electroshop.monitoring.collector;

import org.junit.jupiter.api.Test;
import ru.electroshop.monitoring.collector.service.ChannelState;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChannelStateTest {
    @Test
    void firstEventNotificationIsNotReported() {
        ChannelState st = new ChannelState();
        assertFalse(st.acceptEvent("{\"type\":\"SHORT_CIRCUIT\",\"ts\":\"old\"}"));
        assertFalse(st.acceptEvent("{\"type\":\"SHORT_CIRCUIT\",\"ts\":\"old\"}"));
        assertTrue(st.acceptEvent("{\"type\":\"SHORT_CIRCUIT\",\"ts\":\"new\"}"));
        assertFalse(st.acceptEvent(""));
        assertFalse(st.acceptEvent(null));
    }
}
