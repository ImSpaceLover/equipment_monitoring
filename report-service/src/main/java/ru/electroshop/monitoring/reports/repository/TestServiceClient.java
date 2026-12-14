package ru.electroshop.monitoring.reports.repository;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;

/** REST client of test-service internal API (DESIGN section 8). */
@Component
public class TestServiceClient {
    private final RestClient client;

    public TestServiceClient(@Value("${reports.test-service-url:http://localhost:8082}") String baseUrl) {
        SimpleClientHttpRequestFactory f = new SimpleClientHttpRequestFactory();
        f.setConnectTimeout(3000);
        f.setReadTimeout(10000);
        this.client = RestClient.builder().baseUrl(baseUrl).requestFactory(f).build();
    }

    /** POST /internal/schedule/{equipmentTestTypeId}/next-date {nextDate, workOrderId}. */
    public void setNextDate(Integer equipmentTestTypeId, LocalDate nextDate, Integer workOrderId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("nextDate", nextDate.toString());
        body.put("workOrderId", workOrderId);
        client.post().uri("/internal/schedule/{id}/next-date", equipmentTestTypeId)
                .contentType(MediaType.APPLICATION_JSON).body(body).retrieve().toBodilessEntity();
    }
}
