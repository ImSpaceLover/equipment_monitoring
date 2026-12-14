package ru.electroshop.monitoring.collector.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import ru.electroshop.monitoring.collector.entity.CommSession;
import ru.electroshop.monitoring.collector.repository.CommSessionRepository;

import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Journal of communication sessions (table comm_session): a row on connect, last_packet_at and packets_received
 * written in batches (every collector.supervision.session-flush-ms), disconnected_at on disconnect.
 */
@Service
public class CommSessionService {
    private static final Logger log = LoggerFactory.getLogger(CommSessionService.class);
    private final CommSessionRepository repo;
    private final Map<Integer, Active> active = new ConcurrentHashMap<>();

    /** Packet counters of the current session of a connection. */
    public static final class Active {
        final long sessionId;
        final Instant connectedAt;
        final AtomicLong packets = new AtomicLong();
        final AtomicReference<Instant> lastPacket = new AtomicReference<>();
        volatile long flushedPackets = -1;

        Active(long sessionId, Instant connectedAt) {
            this.sessionId = sessionId;
            this.connectedAt = connectedAt;
        }

        public long sessionId() { return sessionId; }
        public Instant connectedAt() { return connectedAt; }
    }

    public CommSessionService(CommSessionRepository repo) {
        this.repo = repo;
    }

    public void closeDangling() {
        int n = repo.closeDangling();
        if (n > 0) {
            log.info("Closed {} communication sessions left open by a previous run", n);
        }
    }

    public synchronized void onConnected(int connectionId) {
        onDisconnected(connectionId);
        try {
            CommSession s = new CommSession();
            s.setConnectionId(connectionId);
            s.setConnectedAt(Instant.now());
            s = repo.save(s);
            active.put(connectionId, new Active(s.getId(), s.getConnectedAt()));
            log.info("Connection {}: communication session {} started", connectionId, s.getId());
        } catch (Exception e) {
            log.warn("Connection {}: comm_session not stored: {}", connectionId, e.toString());
        }
    }

    public synchronized void onDisconnected(int connectionId) {
        Active a = active.remove(connectionId);
        if (a != null) {
            try {
                repo.close(a.sessionId, a.lastPacket.get(), a.packets.get(), Instant.now());
                log.info("Connection {}: communication session {} closed ({} packets)", connectionId, a.sessionId,
                        a.packets.get());
            } catch (Exception e) {
                log.warn("Connection {}: comm_session {} not closed: {}", connectionId, a.sessionId, e.toString());
            }
        }
    }

    public void packet(int connectionId, Instant at) {
        Active a = active.get(connectionId);
        if (a != null) {
            a.packets.incrementAndGet();
            a.lastPacket.set(at);
        }
    }

    public Active current(int connectionId) {
        return active.get(connectionId);
    }

    @Scheduled(fixedDelayString = "${collector.supervision.session-flush-ms:5000}")
    public void flush() {
        for (Active a : active.values()) {
            long packets = a.packets.get();
            if (packets == a.flushedPackets) {
                continue;
            }
            try {
                repo.updateCounters(a.sessionId, a.lastPacket.get(), packets);
                a.flushedPackets = packets;
            } catch (Exception e) {
                log.warn("comm_session {} not updated: {}", a.sessionId, e.toString());
            }
        }
    }
}
