package ru.electroshop.monitoring.collector.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.electroshop.monitoring.collector.dto.ChannelInfo;
import ru.electroshop.monitoring.collector.dto.FailureDto;
import ru.electroshop.monitoring.collector.entity.AsutpConnection;
import ru.electroshop.monitoring.collector.entity.SystemFailure;
import ru.electroshop.monitoring.collector.repository.AsutpConnectionRepository;
import ru.electroshop.monitoring.collector.repository.CollectorQueries;
import ru.electroshop.monitoring.collector.repository.SystemFailureRepository;
import ru.electroshop.monitoring.collector.repository.TelemetryProducer;
import ru.electroshop.monitoring.common.audit.AuditPublisher;
import ru.electroshop.monitoring.common.messages.SystemHealth;
import ru.electroshop.monitoring.common.model.HealthKind;
import ru.electroshop.monitoring.common.security.MonitoringPrincipal;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/** system_failure rows and the matching system.health messages. */
@Service
public class FailureService {
    private static final Logger log = LoggerFactory.getLogger(FailureService.class);
    public static final String SOURCE = "collector";

    private final SystemFailureRepository repo;
    private final AsutpConnectionRepository connections;
    private final CollectorQueries queries;
    private final TelemetryProducer producer;
    private final ObjectProvider<AuditPublisher> audit;

    public FailureService(SystemFailureRepository repo, AsutpConnectionRepository connections,
                          CollectorQueries queries, TelemetryProducer producer, ObjectProvider<AuditPublisher> audit) {
        this.repo = repo;
        this.connections = connections;
        this.queries = queries;
        this.producer = producer;
        this.audit = audit;
    }

    /** Open failures of the supervision ('sensor' / 'connection') left by a previous run. */
    public List<SystemFailure> openSupervisionFailures() {
        return repo.findByStatusAndKindIn("open", List.of("sensor", "connection"));
    }

    /**
     * Stores a NO_DATA failure and publishes it. For kind 'connection' channel_id is a representative channel of the
     * equipment (so the failure list shows the equipment); the parameter is not shown for that kind.
     */
    public long openNoData(FailureKey key, ChannelInfo ch) {
        Instant now = Instant.now();
        String description = describe(key, ch);
        SystemFailure f = new SystemFailure();
        f.setKind(key.kind());
        f.setConnectionId(key.connectionId());
        f.setChannelId(ch.id());
        f.setDescription(description);
        f.setDetectedAt(now);
        f.setStatus("open");
        f = repo.save(f);
        log.warn("Failure {} opened: {}", f.getId(), description);
        producer.sendHealth(new SystemHealth(now, SOURCE, HealthKind.NO_DATA.name(),
                "sensor".equals(key.kind()) ? ch.id() : null, f.getId(), key.equipmentCode(),
                "sensor".equals(key.kind()) ? ch.parameterCode() : null, description));
        return f.getId();
    }

    public void resolveNoData(long failureId, FailureKey key, ChannelInfo ch) {
        Instant now = Instant.now();
        repo.resolve(failureId, now);
        String description = "sensor".equals(key.kind())
                ? "Поступление данных восстановлено: " + key.equipmentCode() + " / " + ch.parameterName()
                + " (канал " + ch.id() + ")"
                : "Поступление данных восстановлено: " + key.equipmentCode() + " (" + connectionName(key.connectionId()) + ")";
        log.info("Failure {} resolved: {}", failureId, description);
        producer.sendHealth(new SystemHealth(now, SOURCE, HealthKind.RESTORED.name(),
                "sensor".equals(key.kind()) ? ch.id() : null, failureId, key.equipmentCode(),
                "sensor".equals(key.kind()) ? ch.parameterCode() : null, description));
    }

    private String describe(FailureKey key, ChannelInfo ch) {
        if ("sensor".equals(key.kind())) {
            return "Нет данных по каналу " + ch.id() + " (" + ch.equipmentCode() + " / " + ch.parameterName() + ", "
                    + ch.signalAddress() + ") более " + ch.maxDelayS() + " с";
        }
        return "Нет данных от АСУ ТП по " + key.equipmentCode() + " (" + connectionName(key.connectionId())
                + ") более " + ch.maxDelayS() + " с: отсутствуют значения всех каналов";
    }

    private String connectionName(int connectionId) {
        return connections.findById(connectionId).map(AsutpConnection::getName).orElse("подключение " + connectionId);
    }

    /** STORAGE_ERROR / SERVICE_DOWN reported by another service (stored once while an equal failure is open). */
    @Transactional
    public void storeExternal(SystemHealth h) {
        String kind = HealthKind.STORAGE_ERROR.name().equals(h.kind()) ? "storage" : "other";
        String prefix = "[" + h.source() + "] " + h.kind();
        if (!repo.findByStatusAndKindAndDescriptionStartingWith("open", kind, prefix).isEmpty()) {
            return;
        }
        SystemFailure f = new SystemFailure();
        f.setKind(kind);
        f.setChannelId(h.channelId() != null && queries.equipmentCodeOfChannel(h.channelId()) != null ? h.channelId() : null);
        f.setDescription(prefix + (h.description() != null ? ": " + h.description() : ""));
        f.setDetectedAt(h.ts() != null ? h.ts() : Instant.now());
        f.setStatus("open");
        f = repo.save(f);
        log.warn("Failure {} stored from {}: {}", f.getId(), h.source(), f.getDescription());
    }

    /** RESTORED from another service: resolves its open storage / other failures. */
    @Transactional
    public void resolveExternal(SystemHealth h) {
        Instant at = h.ts() != null ? h.ts() : Instant.now();
        for (String kind : List.of("storage", "other")) {
            for (SystemFailure f : repo.findByStatusAndKindAndDescriptionStartingWith("open", kind, "[" + h.source() + "]")) {
                if (f.getDetectedAt() != null && at.isBefore(f.getDetectedAt())) {
                    continue;
                }
                repo.resolve(f.getId(), at);
                log.info("Failure {} resolved by {}", f.getId(), h.source());
            }
        }
    }

    /** Operator confirms the elimination of a failure: status closed, confirmed_by, resolved_at if empty. */
    @Transactional
    public FailureDto confirm(long id, MonitoringPrincipal user) {
        SystemFailure f = repo.findById(id).orElseThrow(() -> new NotFoundException("Сбой " + id + " не найден"));
        String before = f.getStatus();
        f.setStatus("closed");
        f.setConfirmedBy(user != null ? user.userId() : null);
        if (f.getResolvedAt() == null) {
            f.setResolvedAt(Instant.now());
        }
        repo.saveAndFlush(f);
        AuditPublisher a = audit.getIfAvailable();
        if (a != null) {
            a.publish("CONFIRM_FAILURE", "system_failure", id,
                    Map.of("kind", f.getKind(), "previousStatus", before,
                            "description", f.getDescription() == null ? "" : f.getDescription()));
        }
        return queries.failure(id);
    }
}
