package ru.electroshop.monitoring.collector.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import ru.electroshop.monitoring.collector.config.CollectorProperties;
import ru.electroshop.monitoring.collector.dto.ChannelInfo;
import ru.electroshop.monitoring.collector.entity.SystemFailure;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Data supervision (spec 5.2): every 500 ms compares the wall time since the last value of each channel with
 * channel.max_delay_s, opens NO_DATA failures and resolves them (RESTORED) when data comes back.
 */
@Service
public class SupervisionService {
    private static final Logger log = LoggerFactory.getLogger(SupervisionService.class);

    private final ChannelRegistry registry;
    private final FailureService failures;
    private final Duration groupWindow;
    /** End of the first connection attempt per connection (start of supervision). */
    private final Map<Integer, Instant> graceStart = new ConcurrentHashMap<>();
    /** Open failures: key -> (failure id, representative channel). */
    private final Map<FailureKey, Open> open = new HashMap<>();
    private volatile boolean started;

    private record Open(long failureId, ChannelInfo channel) {
    }

    public SupervisionService(ChannelRegistry registry, FailureService failures, CollectorProperties props) {
        this.registry = registry;
        this.failures = failures;
        this.groupWindow = Duration.ofSeconds(props.supervision().groupWindowS());
    }

    /** Adopts open failures of a previous run so that they are not duplicated. */
    public synchronized void start() {
        Map<Integer, ChannelInfo> byId = registry.byId();
        for (SystemFailure f : failures.openSupervisionFailures()) {
            ChannelInfo ch = f.getChannelId() != null ? byId.get(f.getChannelId()) : null;
            if (ch == null) {
                continue;
            }
            FailureKey key = "sensor".equals(f.getKind())
                    ? FailureKey.sensor(ch.connectionId(), ch.equipmentCode(), ch.id())
                    : FailureKey.equipment(ch.connectionId(), ch.equipmentCode());
            open.putIfAbsent(key, new Open(f.getId(), ch));
        }
        if (!open.isEmpty()) {
            log.info("Adopted {} open failures of a previous run", open.size());
        }
        started = true;
    }

    /** Called when the first connection attempt of a connection has finished (successfully or not). */
    public void firstAttemptFinished(int connectionId) {
        graceStart.putIfAbsent(connectionId, Instant.now());
    }

    @Scheduled(fixedDelayString = "${collector.supervision.period-ms:500}", initialDelay = 1000)
    public synchronized void check() {
        if (!started) {
            return;
        }
        List<ChannelInfo> channels = registry.channels();
        Instant now = Instant.now();
        SupervisionPlanner.Plan plan = SupervisionPlanner.plan(channels,
                id -> registry.state(id).lastReceivedAt(), graceStart, now, groupWindow);
        try {
            for (Map.Entry<FailureKey, ChannelInfo> e : plan.late().entrySet()) {
                if (!open.containsKey(e.getKey())) {
                    long id = failures.openNoData(e.getKey(), e.getValue());
                    open.put(e.getKey(), new Open(id, e.getValue()));
                }
            }
            var it = open.entrySet().iterator();
            while (it.hasNext()) {
                var e = it.next();
                if (!plan.keepsOpen(e.getKey())) {
                    failures.resolveNoData(e.getValue().failureId(), e.getKey(), e.getValue().channel());
                    it.remove();
                }
            }
        } catch (Exception ex) {
            log.warn("Supervision step failed: {}", ex.toString());
        }
    }

    public synchronized boolean isOpen(FailureKey key) {
        return open.containsKey(key);
    }
}
