package ru.electroshop.monitoring.processing.controller;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import ru.electroshop.monitoring.processing.service.TestValidationService;
import ru.electroshop.monitoring.common.kafka.KafkaJson;
import ru.electroshop.monitoring.common.kafka.Topics;
import ru.electroshop.monitoring.common.messages.TestResultsMessage;

/** tests.results (earliest: a protocol sent while processing was down is still validated). */
@Component
public class TestResultsListener {
    private static final Logger log = LoggerFactory.getLogger(TestResultsListener.class);
    private final TestValidationService validation;

    public TestResultsListener(TestValidationService validation) {
        this.validation = validation;
    }

    @KafkaListener(topics = Topics.TESTS_RESULTS, groupId = "processing-service",
            properties = "auto.offset.reset=earliest")
    public void onResults(String json) {
        try {
            TestResultsMessage msg = KafkaJson.read(json, TestResultsMessage.class);
            if (msg.protocolId() == null) {
                log.warn("tests.results without protocolId ignored: {}", json);
                return;
            }
            validation.submit(msg);
        } catch (Exception e) {
            log.warn("tests.results message ignored: {} ({})", e.toString(), json);
        }
    }
}
