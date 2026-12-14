package ru.electroshop.monitoring.collector.service;

import org.springframework.stereotype.Service;
import ru.electroshop.monitoring.collector.dto.ChannelInfo;
import ru.electroshop.monitoring.collector.dto.ChannelStatusDto;
import ru.electroshop.monitoring.collector.dto.ConnectionDto;
import ru.electroshop.monitoring.collector.entity.AsutpConnection;
import ru.electroshop.monitoring.collector.repository.AsutpConnectionRepository;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** Operator views: channel table and connections with their live state. */
@Service
public class StatusService {
    private final ChannelRegistry registry;
    private final AsutpConnectionRepository connections;
    private final OpcUaClientManager clients;
    private final CommSessionService sessions;

    public StatusService(ChannelRegistry registry, AsutpConnectionRepository connections, OpcUaClientManager clients,
                         CommSessionService sessions) {
        this.registry = registry;
        this.connections = connections;
        this.clients = clients;
        this.sessions = sessions;
    }

    public List<ChannelStatusDto> channels(String equipmentId) {
        Instant now = Instant.now();
        List<ChannelStatusDto> result = new ArrayList<>();
        for (ChannelInfo c : registry.channels()) {
            if (equipmentId != null && !equipmentId.equals(c.equipmentCode())) {
                continue;
            }
            ChannelState st = registry.state(c.id());
            Instant last = st.lastReceivedAt();
            Double age = last == null ? null : Duration.between(last, now).toMillis() / 1000.0;
            String status = last == null ? "no_data" : (age > c.maxDelayS() ? "late" : "ok");
            result.add(new ChannelStatusDto(c.id(), c.connectionId(), c.equipmentCode(), c.parameterCode(),
                    c.parameterName(), c.unit(), c.signalAddress(), c.maxDelayS(), st.lastValue(), st.lastText(),
                    st.opcStatus(), st.lastSourceTs(), last, age, status));
        }
        return result;
    }

    public List<ConnectionDto> connections() {
        List<ConnectionDto> result = new ArrayList<>();
        for (AsutpConnection c : connections.findAll()) {
            OpcUaConnection client = clients.client(c.getId());
            CommSessionService.Active s = sessions.current(c.getId());
            result.add(new ConnectionDto(c.getId(), c.getName(), c.getProtocol(), c.getAddress(),
                    Boolean.TRUE.equals(c.getIsActive()) ? clients.effectiveAddress(c) : null, c.getPollPeriodS(),
                    Boolean.TRUE.equals(c.getIsActive()), client != null && client.isConnected(),
                    s != null ? s.sessionId() : null, client != null ? client.connectedSince() : null,
                    registry.channelsOf(c.getId()).size()));
        }
        result.sort((a, b) -> Integer.compare(a.id(), b.id()));
        return result;
    }
}
