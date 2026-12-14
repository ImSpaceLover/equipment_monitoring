package ru.electroshop.monitoring.processing.service;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import ru.electroshop.monitoring.processing.dto.ValidationResult;
import ru.electroshop.monitoring.processing.repository.ProcessingQueries;
import ru.electroshop.monitoring.processing.repository.TestServiceClient;
import ru.electroshop.monitoring.common.messages.TestResultsMessage;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** tests.results -> checks (TestValidator) -> REST callback to test-service (in a background thread with retries). */
@Service
public class TestValidationService {
    private static final Logger log = LoggerFactory.getLogger(TestValidationService.class);
    private final ProcessingQueries queries;
    private final TestServiceClient client;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "test-validation");
        t.setDaemon(true);
        return t;
    });

    public TestValidationService(ProcessingQueries queries, TestServiceClient client) {
        this.queries = queries;
        this.client = client;
    }

    public void submit(TestResultsMessage msg) {
        executor.execute(() -> {
            try {
                ValidationResult result = validate(msg);
                client.sendValidation(msg.protocolId(), result);
            } catch (Exception e) {
                log.error("Protocol {}: validation failed: {}", msg.protocolId(), e.toString(), e);
            }
        });
    }

    public ValidationResult validate(TestResultsMessage msg) {
        List<TestValidator.Limit> conditions = queries.testConditions(msg.testTypeCode());
        var ranges = queries.unitRanges(msg.equipmentId());
        List<TestValidator.Limit> norms = queries.testNorms(msg.testTypeCode(), msg.equipmentId());
        TestValidator.Instrument instrument = instrument(msg.protocolId());
        ValidationResult r = TestValidator.validate(msg, conditions, ranges, norms, instrument);
        log.info("Protocol {} ({} {}): ok={}, remarks={}, notes={}", msg.protocolId(), msg.equipmentId(),
                msg.testTypeCode(), r.ok(), r.remarks(), r.notes());
        return r;
    }

    /** The protocol row may be committed slightly after the message: up to 3 reads, 1 s apart. */
    private TestValidator.Instrument instrument(int protocolId) {
        for (int i = 0; i < 3; i++) {
            Optional<Optional<TestValidator.Instrument>> p = queries.protocolInstrument(protocolId);
            if (p.isPresent()) {
                return p.get().orElse(null);
            }
            try {
                Thread.sleep(1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        log.warn("Protocol {} not found: instrument verification not checked", protocolId);
        return null;
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdownNow();
    }
}
