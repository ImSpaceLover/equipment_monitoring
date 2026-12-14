package ru.electroshop.monitoring.collector.service;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import ru.electroshop.monitoring.collector.dto.ChannelInfo;
import ru.electroshop.monitoring.collector.repository.TelemetryProducer;
import ru.electroshop.monitoring.common.messages.TelemetryRaw;

import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Converts OPC UA values of channels into telemetry.raw messages; counts unknown signals. */
@Service
public class SignalProcessor {
    private static final Logger log = LoggerFactory.getLogger(SignalProcessor.class);
    public static final String GOOD = "Good";

    private final ChannelRegistry registry;
    private final TelemetryProducer producer;
    private final CommSessionService sessions;
    private final Counter unknownCounter;
    private final Map<String, Long> unknownLogged = new ConcurrentHashMap<>();

    public SignalProcessor(ChannelRegistry registry, TelemetryProducer producer, CommSessionService sessions,
                           MeterRegistry meters) {
        this.registry = registry;
        this.producer = producer;
        this.sessions = sessions;
        this.unknownCounter = Counter.builder("collector.unknown.signals")
                .description("Values of OPC UA signals that have no row in table channel").register(meters);
    }

    /**
     * One value of a configured channel.
     *
     * @param value     the OPC UA variant value (Number, Boolean, String or null)
     * @param opcStatus "Good" or the status name
     * @param sourceTs  source timestamp (server time or wall time as fallback)
     */
    public void onValue(ChannelInfo ch, Object value, String opcStatus, Instant sourceTs) {
        Instant now = Instant.now();
        Instant ts = sourceTs != null ? sourceTs : now;
        ChannelState st = registry.state(ch.id());
        sessions.packet(ch.connectionId(), now);
        if (ch.isText()) {
            String text = value == null ? null : value.toString();
            st.received(now, null, text, opcStatus, ts);
            if (st.acceptEvent(text)) {
                producer.sendRaw(new TelemetryRaw(ts, ch.equipmentCode(), ch.id(), ch.parameterCode(), null,
                        opcStatus, text));
            }
            return;
        }
        Double v = toDouble(value);
        if (v != null) {
            v = v * ch.scale() + ch.offset();
        }
        st.received(now, v, null, opcStatus, ts);
        producer.sendRaw(new TelemetryRaw(ts, ch.equipmentCode(), ch.id(), ch.parameterCode(), v, opcStatus, null));
    }

    /** A value of a signal that is not in table channel: log (at most once a minute per signal) and count. */
    public void onUnknown(int connectionId, String signal) {
        unknownCounter.increment();
        sessions.packet(connectionId, Instant.now());
        long now = System.currentTimeMillis();
        Long last = unknownLogged.get(signal);
        if (last == null || now - last > 60_000) {
            unknownLogged.put(signal, now);
            log.warn("Unknown signal {} of connection {} (no channel): value not sent", signal, connectionId);
        }
    }

    public double unknownCount() {
        return unknownCounter.count();
    }

    static Double toDouble(Object value) {
        if (value instanceof Boolean b) {
            return b ? 1.0 : 0.0;
        }
        if (value instanceof Number n) {
            double d = n.doubleValue();
            return Double.isFinite(d) ? d : null;
        }
        if (value instanceof String s) {
            try {
                return Double.parseDouble(s.trim());
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }
}
