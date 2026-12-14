package ru.electroshop.monitoring.processing.repository;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import ru.electroshop.monitoring.processing.config.ProcessingProperties;
import ru.electroshop.monitoring.processing.dto.ValidationResult;
import ru.electroshop.monitoring.common.kafka.KafkaJson;

/** REST call processing -> test-service: POST /internal/protocols/{id}/validation (with retries). */
@Component
public class TestServiceClient {
    private static final Logger log = LoggerFactory.getLogger(TestServiceClient.class);
    private final RestClient rest;
    private final int retries;

    public TestServiceClient(ProcessingProperties props) {
        SimpleClientHttpRequestFactory f = new SimpleClientHttpRequestFactory();
        f.setConnectTimeout(3000);
        f.setReadTimeout(10000);
        this.rest = RestClient.builder().baseUrl(props.testServiceUrl()).requestFactory(f).build();
        this.retries = Math.max(1, props.testServiceRetries());
    }

    /** @return true if test-service accepted the result */
    public boolean sendValidation(int protocolId, ValidationResult result) {
        String body = KafkaJson.write(result);
        for (int attempt = 1; attempt <= retries; attempt++) {
            try {
                rest.post().uri("/internal/protocols/{id}/validation", protocolId)
                        .contentType(MediaType.APPLICATION_JSON).body(body).retrieve().toBodilessEntity();
                log.info("Protocol {}: validation sent (ok={}, remarks={}, notes={})", protocolId, result.ok(),
                        result.remarks().size(), result.notes().size());
                return true;
            } catch (HttpClientErrorException e) {
                log.warn("Protocol {}: test-service rejected the validation: {}", protocolId, e.getStatusCode());
                return false;
            } catch (Exception e) {
                log.warn("Protocol {}: test-service not available (attempt {}/{}): {}", protocolId, attempt, retries,
                        e.getMessage());
                if (attempt < retries) {
                    try {
                        Thread.sleep(2000L * attempt);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        return false;
                    }
                }
            }
        }
        return false;
    }
}
