package ru.electroshop.monitoring.tests.repository;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import ru.electroshop.monitoring.common.kafka.KafkaJson;
import ru.electroshop.monitoring.common.kafka.Topics;
import ru.electroshop.monitoring.common.messages.NotificationMessage;
import ru.electroshop.monitoring.common.messages.TestResultsMessage;

/** Kafka producer of test-service (tests.results, notifications). Key = equipment code. */
@Component
public class KafkaEvents {
    private static final Logger log = LoggerFactory.getLogger(KafkaEvents.class);
    private final KafkaTemplate<String, String> kafka;

    public KafkaEvents(KafkaTemplate<String, String> kafka) {
        this.kafka = kafka;
    }

    /**
     * Publishes tests.results after the current transaction commits (processing-service calls back
     * /internal/protocols/{id}/validation, so the protocol must already be visible), immediately if none.
     */
    public void publishTestResultsAfterCommit(TestResultsMessage m) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    publishTestResults(m);
                }
            });
        } else {
            publishTestResults(m);
        }
    }

    public void publishTestResults(TestResultsMessage m) {
        send(Topics.TESTS_RESULTS, m.equipmentId(), KafkaJson.write(m));
    }

    public void publishNotification(NotificationMessage m) {
        send(Topics.NOTIFICATIONS, m.equipmentId(), KafkaJson.write(m));
    }

    private void send(String topic, String key, String json) {
        try {
            kafka.send(topic, key, json).whenComplete((r, ex) -> {
                if (ex != null) {
                    log.warn("Kafka send to {} failed: {}", topic, ex.getMessage());
                }
            });
        } catch (Exception e) {
            log.warn("Kafka send to {} failed: {}", topic, e.getMessage());
        }
    }
}
