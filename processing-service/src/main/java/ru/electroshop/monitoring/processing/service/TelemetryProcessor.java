package ru.electroshop.monitoring.processing.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import ru.electroshop.monitoring.processing.config.ProcessingProperties;
import ru.electroshop.monitoring.processing.repository.MeasurementJdbcRepository.Row;
import ru.electroshop.monitoring.processing.repository.ProcessingProducer;
import ru.electroshop.monitoring.processing.repository.ProcessingQueries;
import ru.electroshop.monitoring.common.messages.TelemetryRaw;
import ru.electroshop.monitoring.common.messages.TelemetryValid;
import ru.electroshop.monitoring.common.model.ParameterCodes;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * telemetry.raw pipeline: validity check (per-channel state in memory), storage of every sample in measurement,
 * minute aggregation -> telemetry.valid; EVENT values -> table event (not aggregated).
 * A repeated sample (same channel and ts) is ignored; a sample older than the previous one (emulator restarted with
 * an earlier model clock) resets the state of the channel.
 */
@Service
public class TelemetryProcessor {
    private static final Logger log = LoggerFactory.getLogger(TelemetryProcessor.class);
    private final ReferenceCache refs;
    private final MeasurementWriter writer;
    private final EventService events;
    private final ProcessingProducer producer;
    private final long idleMs;
    private final Map<Integer, ValidityChecker.State> states = new HashMap<>();
    private final Map<Integer, Instant> lastTs = new HashMap<>();
    private final MinuteAggregator aggregator = new MinuteAggregator();
    private final Map<Integer, Long> unknownLogged = new HashMap<>();

    public TelemetryProcessor(ReferenceCache refs, MeasurementWriter writer, EventService events,
                              ProcessingProducer producer, ProcessingProperties props) {
        this.refs = refs;
        this.writer = writer;
        this.events = events;
        this.producer = producer;
        this.idleMs = props.bucketIdleS() * 1000;
    }

    public synchronized void process(TelemetryRaw raw) {
        if (raw == null || raw.channelId() == null || raw.ts() == null || raw.equipmentId() == null
                || raw.parameterCode() == null) {
            log.warn("telemetry.raw without channelId/ts/equipmentId/parameterCode ignored: {}", raw);
            return;
        }
        int channelId = raw.channelId();
        ProcessingQueries.ChannelRef ch = refs.channel(channelId);
        if (ch == null) {
            refs.reloadIfStale();
            ch = refs.channel(channelId);
        }
        Instant prev = lastTs.get(channelId);
        if (prev != null) {
            if (raw.ts().equals(prev)) {
                return;
            }
            if (raw.ts().isBefore(prev)) {
                log.info("Channel {}: time went back from {} to {}, state reset", channelId, prev, raw.ts());
                states.remove(channelId);
            }
        }
        lastTs.put(channelId, raw.ts());

        if (ParameterCodes.EVENT.equals(raw.parameterCode())) {
            if (raw.text() == null || raw.text().isBlank()) {
                return;
            }
            EventService.ParsedEvent e = events.store(raw);
            if (ch != null) {
                writer.add(new Row(channelId, raw.ts(), e.current(), "valid", null));
            }
            return;
        }

        ValidityChecker.State st = states.computeIfAbsent(channelId, k -> new ValidityChecker.State());
        ValidityChecker.Rule rule = refs.rule(raw.equipmentId(), raw.parameterCode());
        ValidityChecker.Result r = ValidityChecker.check(rule, st, raw.ts(), raw.value(), raw.opcStatus());
        if (ch != null) {
            writer.add(new Row(channelId, raw.ts(), raw.value(), r.valid() ? "valid" : "invalid",
                    r.valid() ? null : reasonId(r.reasonCode())));
        } else {
            logUnknown(channelId);
        }
        publish(aggregator.add(channelId, raw.equipmentId(), raw.parameterCode(), raw.ts(), raw.value(), r.valid(),
                r.reasonCode(), System.currentTimeMillis()));
    }

    private Integer reasonId(String code) {
        Integer id = refs.reasonId(code);
        if (id == null) {
            refs.reloadIfStale();
            id = refs.reasonId(code);
        }
        return id;
    }

    @Scheduled(fixedDelay = 1000)
    public synchronized void flushIdle() {
        publish(aggregator.flushIdle(System.currentTimeMillis(), idleMs));
    }

    private void publish(List<TelemetryValid> messages) {
        messages.forEach(producer::sendValid);
    }

    private void logUnknown(int channelId) {
        long now = System.currentTimeMillis();
        Long last = unknownLogged.get(channelId);
        if (last == null || now - last > 60_000) {
            unknownLogged.put(channelId, now);
            log.warn("Channel {} not found in table channel: sample not stored", channelId);
        }
    }
}
