package ru.electroshop.monitoring.collector;

import org.junit.jupiter.api.Test;
import ru.electroshop.monitoring.collector.dto.ChannelInfo;
import ru.electroshop.monitoring.collector.service.FailureKey;
import ru.electroshop.monitoring.collector.service.SupervisionPlanner;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SupervisionPlannerTest {
    private static final Instant NOW = Instant.parse("2026-12-14T10:00:00Z");
    private static final Duration WINDOW = Duration.ofSeconds(2);

    private static ChannelInfo ch(int id, String eq, String param, int maxDelay) {
        return new ChannelInfo(id, 1, "ns=2;s=" + eq + "/" + param, 1, 0, maxDelay, eq, param, param, null,
                "EVENT".equals(param) ? "text" : "numeric");
    }

    private final List<ChannelInfo> channels = List.of(
            ch(1, "TSN-1", "I_HV", 9), ch(2, "TSN-1", "TOP_OIL", 9), ch(3, "TSN-1", "EVENT", 86400),
            ch(4, "TSN-2", "I_HV", 9), ch(5, "TSN-2", "TOP_OIL", 9));

    private SupervisionPlanner.Plan plan(Map<Integer, Instant> last) {
        return SupervisionPlanner.plan(channels, last::get, Map.of(1, NOW.minusSeconds(100)), NOW, WINDOW);
    }

    private static Map<Integer, Instant> allAt(Instant t) {
        Map<Integer, Instant> m = new HashMap<>();
        for (int i = 1; i <= 5; i++) {
            m.put(i, t);
        }
        return m;
    }

    @Test
    void freshDataNoFailure() {
        assertTrue(plan(allAt(NOW.minusSeconds(1))).late().isEmpty());
    }

    @Test
    void singleChannelLateIsSensorFailure() {
        Map<Integer, Instant> last = allAt(NOW.minusSeconds(1));
        last.put(2, NOW.minusSeconds(10));
        var p = plan(last);
        assertEquals(1, p.late().size());
        assertTrue(p.late().containsKey(FailureKey.sensor(1, "TSN-1", 2)));
    }

    @Test
    void allChannelsOfEquipmentLateIsOneConnectionFailure() {
        Map<Integer, Instant> last = allAt(NOW.minusSeconds(1));
        last.put(1, NOW.minusSeconds(10));
        last.put(2, NOW.minusSeconds(9).minusMillis(500));
        var p = plan(last);
        assertEquals(1, p.late().size());
        assertTrue(p.late().containsKey(FailureKey.equipment(1, "TSN-1")));
        assertTrue(p.hold().contains(FailureKey.sensor(1, "TSN-1", 2)));
    }

    @Test
    void waitsWhileTheOtherChannelsAreNearlyLate() {
        Map<Integer, Instant> last = allAt(NOW.minusSeconds(1));
        last.put(1, NOW.minusSeconds(10));
        last.put(2, NOW.minusSeconds(8));
        var p = plan(last);
        assertTrue(p.late().isEmpty());
        assertTrue(p.hold().contains(FailureKey.sensor(1, "TSN-1", 1)));
    }

    @Test
    void neverReceivedCountsFromGraceStart() {
        var p = plan(new HashMap<>());
        assertTrue(p.late().containsKey(FailureKey.equipment(1, "TSN-1")));
        assertTrue(p.late().containsKey(FailureKey.equipment(1, "TSN-2")));
        assertEquals(2, p.late().size());
    }

    @Test
    void connectionInGracePeriodIsSkipped() {
        var p = SupervisionPlanner.plan(channels, id -> null, Map.of(), NOW, WINDOW);
        assertTrue(p.late().isEmpty());
        assertTrue(p.keepsOpen(FailureKey.sensor(1, "TSN-1", 1)));
    }
}
