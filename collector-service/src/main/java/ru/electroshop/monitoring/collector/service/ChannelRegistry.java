package ru.electroshop.monitoring.collector.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import ru.electroshop.monitoring.collector.dto.ChannelInfo;
import ru.electroshop.monitoring.collector.repository.CollectorQueries;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * Channels of the active connections (table channel), loaded once at startup, and their live state.
 * Changes of the channel table take effect after a restart of the collector.
 */
@Service
public class ChannelRegistry {
    private static final Logger log = LoggerFactory.getLogger(ChannelRegistry.class);
    private final CollectorQueries queries;
    private volatile List<ChannelInfo> channels = List.of();
    private final Map<Integer, ChannelState> states = new ConcurrentHashMap<>();

    public ChannelRegistry(CollectorQueries queries) {
        this.queries = queries;
    }

    public synchronized List<ChannelInfo> load() {
        channels = List.copyOf(queries.activeChannels());
        channels.forEach(c -> states.computeIfAbsent(c.id(), id -> new ChannelState()));
        log.info("Loaded {} channels of active connections", channels.size());
        return channels;
    }

    public List<ChannelInfo> channels() {
        return channels;
    }

    public List<ChannelInfo> channelsOf(int connectionId) {
        return channels.stream().filter(c -> c.connectionId() == connectionId).toList();
    }

    public Map<Integer, ChannelInfo> byId() {
        return channels.stream().collect(Collectors.toMap(ChannelInfo::id, c -> c));
    }

    public ChannelState state(int channelId) {
        return states.computeIfAbsent(channelId, id -> new ChannelState());
    }
}
