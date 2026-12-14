package ru.electroshop.monitoring.processing.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import ru.electroshop.monitoring.processing.config.ProcessingProperties;
import ru.electroshop.monitoring.processing.repository.ProcessingProducer;
import ru.electroshop.monitoring.common.messages.SystemHealth;
import ru.electroshop.monitoring.common.model.HealthKind;

import java.time.Instant;

/**
 * Storage errors -> system.health STORAGE_ERROR (source "processing", at most once per storage-error-interval-s);
 * the first successful write afterwards -> RESTORED (collector stores / resolves the failure).
 */
@Service
public class StorageHealth {
    private static final Logger log = LoggerFactory.getLogger(StorageHealth.class);
    public static final String SOURCE = "processing";
    private final ProcessingProducer producer;
    private final long intervalMs;
    private long lastReport;
    private boolean inError;

    public StorageHealth(ProcessingProducer producer, ProcessingProperties props) {
        this.producer = producer;
        this.intervalMs = props.storageErrorIntervalS() * 1000;
    }

    public synchronized void error(String what, Throwable e) {
        long now = System.currentTimeMillis();
        inError = true;
        if (now - lastReport >= intervalMs) {
            lastReport = now;
            String description = "Ошибка записи в БД (" + what + "): " + rootMessage(e);
            log.error(description);
            producer.sendHealth(new SystemHealth(Instant.now(), SOURCE, HealthKind.STORAGE_ERROR.name(), null, null,
                    null, null, description));
        }
    }

    public synchronized void ok() {
        if (inError) {
            inError = false;
            lastReport = 0;
            log.info("Storage restored");
            producer.sendHealth(new SystemHealth(Instant.now(), SOURCE, HealthKind.RESTORED.name(), null, null, null,
                    null, "Запись в БД восстановлена"));
        }
    }

    public synchronized boolean inError() {
        return inError;
    }

    private static String rootMessage(Throwable e) {
        Throwable t = e;
        while (t.getCause() != null && t.getCause() != t) {
            t = t.getCause();
        }
        String m = t.getMessage();
        return m == null ? t.getClass().getSimpleName() : (m.length() > 300 ? m.substring(0, 300) : m);
    }
}
