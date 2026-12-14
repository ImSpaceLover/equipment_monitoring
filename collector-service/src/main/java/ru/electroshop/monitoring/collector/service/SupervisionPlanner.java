package ru.electroshop.monitoring.collector.service;

import ru.electroshop.monitoring.collector.dto.ChannelInfo;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * Pure decision logic of the data supervision (no I/O, unit tested).
 * <ul>
 * <li>A channel is late when the wall time since its last value (or since the end of the first connection attempt,
 * if nothing was received yet) exceeds channel.max_delay_s.</li>
 * <li>If all non-text channels of an equipment on a connection are late, one "connection" failure is raised for the
 * equipment instead of one "sensor" failure per channel.</li>
 * <li>If they are all silent for at least max_delay_s - groupWindow but not all late yet, the decision waits
 * (at most groupWindow), so that a communication loss does not first create single-channel failures.</li>
 * <li>Connections whose first connection attempt has not finished yet are not supervised (grace period).</li>
 * </ul>
 */
public final class SupervisionPlanner {

    /**
     * @param late      failures that must be open, with a representative channel (for the equipment of the failure)
     * @param hold      failures that must be neither opened nor resolved now
     * @param skippedConnections connections in their grace period
     */
    public record Plan(Map<FailureKey, ChannelInfo> late, Set<FailureKey> hold, Set<Integer> skippedConnections) {
        public boolean keepsOpen(FailureKey k) {
            return late.containsKey(k) || hold.contains(k) || skippedConnections.contains(k.connectionId());
        }
    }

    private SupervisionPlanner() {
    }

    public static Plan plan(List<ChannelInfo> channels, Function<Integer, Instant> lastReceived,
                            Map<Integer, Instant> graceStart, Instant now, Duration groupWindow) {
        Map<FailureKey, ChannelInfo> late = new LinkedHashMap<>();
        Set<FailureKey> hold = new HashSet<>();
        Set<Integer> skipped = new HashSet<>();
        Map<FailureKey, List<ChannelInfo>> groups = new LinkedHashMap<>();
        for (ChannelInfo c : channels) {
            groups.computeIfAbsent(FailureKey.equipment(c.connectionId(), c.equipmentCode()), k -> new ArrayList<>())
                    .add(c);
        }
        for (Map.Entry<FailureKey, List<ChannelInfo>> g : groups.entrySet()) {
            FailureKey eqKey = g.getKey();
            Instant grace = graceStart.get(eqKey.connectionId());
            if (grace == null) {
                skipped.add(eqKey.connectionId());
                continue;
            }
            Map<ChannelInfo, Duration> silence = new HashMap<>();
            for (ChannelInfo c : g.getValue()) {
                Instant last = lastReceived.apply(c.id());
                Instant base = last != null ? last : grace;
                silence.put(c, Duration.between(base, now));
            }
            List<ChannelInfo> core = g.getValue().stream().filter(c -> !c.isText()).toList();
            boolean allLate = !core.isEmpty() && core.stream().allMatch(c -> isLate(silence.get(c), c));
            boolean allNearlyLate = !core.isEmpty() && core.stream().allMatch(c ->
                    silence.get(c).compareTo(Duration.ofSeconds(Math.max(1, c.maxDelayS() - groupWindow.toSeconds()))) > 0);
            if (allLate) {
                late.put(eqKey, core.getFirst());
                for (ChannelInfo c : g.getValue()) {
                    hold.add(FailureKey.sensor(c.connectionId(), c.equipmentCode(), c.id()));
                }
                continue;
            }
            for (ChannelInfo c : g.getValue()) {
                FailureKey k = FailureKey.sensor(c.connectionId(), c.equipmentCode(), c.id());
                if (!isLate(silence.get(c), c)) {
                    continue;
                }
                if (allNearlyLate && !c.isText()) {
                    hold.add(k);
                } else {
                    late.put(k, c);
                }
            }
        }
        return new Plan(late, hold, skipped);
    }

    private static boolean isLate(Duration silence, ChannelInfo c) {
        return silence.compareTo(Duration.ofSeconds(c.maxDelayS())) > 0;
    }
}
