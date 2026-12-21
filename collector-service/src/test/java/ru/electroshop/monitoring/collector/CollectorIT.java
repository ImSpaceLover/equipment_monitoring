package ru.electroshop.monitoring.collector;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import ru.electroshop.monitoring.collector.dto.ChannelInfo;
import ru.electroshop.monitoring.collector.service.ChannelRegistry;
import ru.electroshop.monitoring.collector.service.SignalProcessor;
import ru.electroshop.monitoring.common.kafka.KafkaJson;
import ru.electroshop.monitoring.common.kafka.Topics;
import ru.electroshop.monitoring.common.messages.SystemHealth;
import ru.electroshop.monitoring.common.messages.TelemetryRaw;
import ru.electroshop.monitoring.common.security.JwtService;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Collector against TimescaleDB + Kafka without an OPC UA server (address override to a closed port):
 * the supervision raises NO_DATA failures within ~10 s, the operator confirms one; a channel value goes to
 * telemetry.raw; configuration endpoints work with roles.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class CollectorIT {
    static {
        TestInfra.start();
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", TestInfra::jdbcUrl);
        r.add("spring.kafka.bootstrap-servers", TestInfra.KAFKA::getBootstrapServers);
        r.add("collector.opcua.address-override", () -> "opc.tcp://127.0.0.1:1/");
        r.add("collector.opcua.reconnect-delay-ms", () -> "1000");
    }

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    JwtService jwt;
    @Autowired
    SignalProcessor signals;
    @Autowired
    ChannelRegistry registry;
    @LocalServerPort
    int port;

    private KafkaConsumer<String, String> consumer(String topic) {
        Properties c = new Properties();
        c.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, TestInfra.KAFKA.getBootstrapServers());
        c.put(ConsumerConfig.GROUP_ID_CONFIG, "it-" + UUID.randomUUID());
        c.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        c.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        c.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        KafkaConsumer<String, String> k = new KafkaConsumer<>(c);
        k.subscribe(List.of(topic));
        return k;
    }

    @Test
    void noDataFailuresAndConfirmation() throws Exception {
        TestInfra.await("2 open connection failures", 30_000, () -> jdbc.queryForObject(
                "SELECT count(*) FROM system_failure WHERE status = 'open' AND kind = 'connection'", Integer.class) == 2);
        assertEquals(0, jdbc.queryForObject(
                "SELECT count(*) FROM system_failure WHERE kind = 'sensor'", Integer.class));

        List<SystemHealth> health = new ArrayList<>();
        try (KafkaConsumer<String, String> k = consumer(Topics.SYSTEM_HEALTH)) {
            long end = System.currentTimeMillis() + 20_000;
            while (health.size() < 2 && System.currentTimeMillis() < end) {
                for (ConsumerRecord<String, String> rec : k.poll(Duration.ofMillis(500))) {
                    health.add(KafkaJson.read(rec.value(), SystemHealth.class));
                }
            }
        }
        assertEquals(2, health.size());
        assertTrue(health.stream().allMatch(h -> "NO_DATA".equals(h.kind()) && "collector".equals(h.source())
                && h.failureId() != null && h.equipmentId() != null));

        RestClient rest = RestClient.builder().baseUrl("http://localhost:" + port).build();
        Integer operatorId = jdbc.queryForObject("SELECT id FROM app_user WHERE login = 'operator'", Integer.class);
        String operator = "Bearer " + jwt.issue("operator", "OPERATOR", operatorId);
        String open = rest.get().uri("/api/collector/failures?status=open").header("Authorization", operator)
                .retrieve().body(String.class);
        assertTrue(open.contains("\"equipmentId\":\"TSN-1\"") && open.contains("\"equipmentId\":\"TSN-2\""), open);
        // history filters: equipment and detected_at period (wall time)
        String tsn1 = rest.get().uri("/api/collector/failures?equipmentId=TSN-1&from={f}&to={t}",
                        Instant.now().minus(Duration.ofHours(1)), Instant.now().plus(Duration.ofHours(1)))
                .header("Authorization", operator).retrieve().body(String.class);
        assertTrue(tsn1.contains("\"equipmentId\":\"TSN-1\"") && !tsn1.contains("\"equipmentId\":\"TSN-2\""), tsn1);
        assertEquals("[]", rest.get().uri("/api/collector/failures?from={f}", Instant.now().plus(Duration.ofHours(1)))
                .header("Authorization", operator).retrieve().body(String.class));
        assertEquals("[]", rest.get().uri("/api/collector/failures?equipmentId=NOPE")
                .header("Authorization", operator).retrieve().body(String.class));

        Long id = jdbc.queryForObject("SELECT min(id) FROM system_failure WHERE status = 'open'", Long.class);
        String confirmed = rest.post().uri("/api/collector/failures/{id}/confirm", id).header("Authorization", operator)
                .retrieve().body(String.class);
        assertTrue(confirmed.contains("\"status\":\"closed\""), confirmed);
        assertEquals(operatorId, jdbc.queryForObject("SELECT confirmed_by FROM system_failure WHERE id = ?",
                Integer.class, id));
        assertNotNull(jdbc.queryForObject("SELECT resolved_at FROM system_failure WHERE id = ?", Object.class, id));

        String channels = rest.get().uri("/api/collector/channels").header("Authorization", operator)
                .retrieve().body(String.class);
        assertTrue(channels.contains("\"status\":\"no_data\""), channels);

        HttpClientErrorException lab = assertThrows(HttpClientErrorException.class, () -> rest.get()
                .uri("/api/collector/channels").header("Authorization", "Bearer " + jwt.issue("lab", "LAB", 1))
                .retrieve().body(String.class));
        assertEquals(403, lab.getStatusCode().value());
        HttpClientErrorException anon = assertThrows(HttpClientErrorException.class, () -> rest.get()
                .uri("/api/collector/channels").retrieve().body(String.class));
        assertEquals(401, anon.getStatusCode().value());
    }

    @Test
    void channelValueGoesToTelemetryRaw() throws Exception {
        ChannelInfo ch = registry.channels().stream()
                .filter(c -> "TSN-2".equals(c.equipmentCode()) && "FANS_ON".equals(c.parameterCode())).findFirst()
                .orElseThrow();
        Instant ts = Instant.parse("2026-07-10T06:00:00Z");
        signals.onValue(ch, Boolean.TRUE, "Good", ts);
        TelemetryRaw got = null;
        try (KafkaConsumer<String, String> k = consumer(Topics.TELEMETRY_RAW)) {
            long end = System.currentTimeMillis() + 20_000;
            while (got == null && System.currentTimeMillis() < end) {
                for (ConsumerRecord<String, String> rec : k.poll(Duration.ofMillis(500))) {
                    TelemetryRaw r = KafkaJson.read(rec.value(), TelemetryRaw.class);
                    if (r.channelId() == ch.id()) {
                        assertEquals("TSN-2", rec.key());
                        got = r;
                    }
                }
            }
        }
        assertNotNull(got);
        assertEquals(1.0, got.value());
        assertEquals("FANS_ON", got.parameterCode());
        assertEquals(ts, got.ts());
        assertEquals("Good", got.opcStatus());
    }

    @Test
    void passportValueHistory() {
        RestClient rest = RestClient.builder().baseUrl("http://localhost:" + port).build();
        String engineer = "Bearer " + jwt.issue("engineer", "ENGINEER", 3);
        String body = rest.put().uri("/api/collector/equipment/TSN-1/passport/REFERENCE_LIFE_H")
                .header("Authorization", engineer).header("Content-Type", "application/json")
                .body("{\"value\": 170000}").retrieve().body(String.class);
        assertTrue(body.contains("\"parameterCode\":\"REFERENCE_LIFE_H\""), body);
        String passport = rest.get().uri("/api/collector/equipment/TSN-1/passport").header("Authorization", engineer)
                .retrieve().body(String.class);
        assertTrue(passport.contains("\"parameterName\":\"Номинальный ток обмотки ВН\"")
                && passport.contains("\"unit\":\"A\""), passport);
        Integer rows = jdbc.queryForObject("""
                SELECT count(*) FROM parameter_value v JOIN equipment_parameter ep ON ep.id = v.equipment_parameter_id
                JOIN equipment e ON e.id = ep.equipment_id JOIN parameter p ON p.id = ep.parameter_id
                WHERE e.code = 'TSN-1' AND p.code = 'REFERENCE_LIFE_H'""", Integer.class);
        assertEquals(2, rows);
        assertEquals(0, jdbc.queryForObject("""
                SELECT count(*) - 1 FROM parameter_value v JOIN equipment_parameter ep ON ep.id = v.equipment_parameter_id
                JOIN equipment e ON e.id = ep.equipment_id JOIN parameter p ON p.id = ep.parameter_id
                WHERE e.code = 'TSN-1' AND p.code = 'REFERENCE_LIFE_H' AND v.valid_to IS NULL
                  AND v.source = 'manual' AND v.value_num = 170000""", Integer.class));
        String eq = rest.get().uri("/api/collector/equipment/TSN-1").header("Authorization", engineer)
                .retrieve().body(String.class);
        assertTrue(eq.contains("\"passport\""), eq);
        HttpClientErrorException forbidden = assertThrows(HttpClientErrorException.class, () -> rest.put()
                .uri("/api/collector/equipment/TSN-1/passport/R")
                .header("Authorization", "Bearer " + jwt.issue("operator", "OPERATOR", 2))
                .header("Content-Type", "application/json").body("{\"value\": 7}").retrieve().body(String.class));
        assertEquals(403, forbidden.getStatusCode().value());
    }
}
