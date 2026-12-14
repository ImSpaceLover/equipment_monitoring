package ru.electroshop.monitoring.collector.service;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import ru.electroshop.monitoring.collector.config.CollectorProperties;
import ru.electroshop.monitoring.collector.entity.AsutpConnection;
import ru.electroshop.monitoring.collector.repository.AsutpConnectionRepository;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Starts one OPC UA client per active asutp_connection when the application is ready. */
@Service
public class OpcUaClientManager {
    private static final Logger log = LoggerFactory.getLogger(OpcUaClientManager.class);

    private final AsutpConnectionRepository connections;
    private final ChannelRegistry registry;
    private final SignalProcessor signals;
    private final CommSessionService sessions;
    private final SupervisionService supervision;
    private final CollectorProperties props;
    private final Map<Integer, OpcUaConnection> clients = new ConcurrentHashMap<>();

    public OpcUaClientManager(AsutpConnectionRepository connections, ChannelRegistry registry, SignalProcessor signals,
                              CommSessionService sessions, SupervisionService supervision, CollectorProperties props) {
        this.connections = connections;
        this.registry = registry;
        this.signals = signals;
        this.sessions = sessions;
        this.supervision = supervision;
        this.props = props;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        sessions.closeDangling();
        registry.load();
        supervision.start();
        List<AsutpConnection> active = connections.findByIsActiveTrueOrderById();
        for (AsutpConnection c : active) {
            if (!"OPC_UA".equalsIgnoreCase(c.getProtocol()) && !c.getAddress().startsWith("opc.tcp://")) {
                log.warn("Connection {} '{}': protocol {} is not supported", c.getId(), c.getName(), c.getProtocol());
                continue;
            }
            OpcUaConnection conn = new OpcUaConnection(c.getId(), c.getName(), effectiveAddress(c),
                    registry.channelsOf(c.getId()), props.opcua(), signals, sessions, supervision);
            clients.put(c.getId(), conn);
            if (props.opcua().enabled()) {
                conn.start();
            } else {
                log.warn("OPC UA clients disabled (collector.opcua.enabled=false)");
                supervision.firstAttemptFinished(c.getId());
            }
        }
    }

    public String effectiveAddress(AsutpConnection c) {
        String override = props.opcua().addressOverride();
        return override != null && !override.isBlank() ? override.trim() : c.getAddress();
    }

    public OpcUaConnection client(int connectionId) {
        return clients.get(connectionId);
    }

    @PreDestroy
    public void stop() {
        clients.values().forEach(OpcUaConnection::stop);
    }
}
