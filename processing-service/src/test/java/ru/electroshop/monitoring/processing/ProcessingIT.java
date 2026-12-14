package ru.electroshop.monitoring.processing;

import com.sun.net.httpserver.HttpServer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import ru.electroshop.monitoring.common.kafka.KafkaJson;
import ru.electroshop.monitoring.common.kafka.Topics;
import ru.electroshop.monitoring.common.messages.TelemetryRaw;
import ru.electroshop.monitoring.common.messages.TelemetryValid;
import ru.electroshop.monitoring.common.messages.TestResultsMessage;
import ru.electroshop.monitoring.common.security.JwtService;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Spec 11: telemetry.raw -> telemetry.valid -> measurement; tests.results with humidity 80 % -> remark. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ProcessingIT {
    private static final BlockingQueue<String> VALIDATIONS = new LinkedBlockingQueue<>();
    private static final HttpServer TEST_SERVICE;

    static {
        TestInfra.start();
        try {
            TEST_SERVICE = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            TEST_SERVICE.createContext("/internal/protocols/", ex -> {
                String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                VALIDATIONS.add(ex.getRequestURI().getPath() + " " + body);
                ex.sendResponseHeaders(204, -1);
                ex.close();
            });
            TEST_SERVICE.start();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", TestInfra::jdbcUrl);
        r.add("spring.kafka.bootstrap-servers", TestInfra.KAFKA::getBootstrapServers);
        r.add("spring.kafka.consumer.auto-offset-reset", () -> "earliest");
        r.add("processing.test-service-url", () -> "http://127.0.0.1:" + TEST_SERVICE.getAddress().getPort());
    }

    @AfterAll
    static void stopServer() {
        TEST_SERVICE.stop(0);
    }

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    JwtService jwt;
    @LocalServerPort
    int port;

    private int channel(String equipment, String parameter) {
        return jdbc.queryForObject("""
                SELECT c.id FROM channel c JOIN equipment_parameter ep ON ep.id = c.equipment_parameter_id
                JOIN equipment e ON e.id = ep.equipment_id JOIN parameter p ON p.id = ep.parameter_id
                WHERE e.code = ? AND p.code = ?""", Integer.class, equipment, parameter);
    }

    private static KafkaProducer<String, String> producer() {
        Properties p = new Properties();
        p.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, TestInfra.KAFKA.getBootstrapServers());
        p.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        p.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        return new KafkaProducer<>(p);
    }

    @Test
    void rawToValidToMeasurement() throws Exception {
        int ch = channel("TSN-1", "TOP_OIL");
        Instant m0 = Instant.parse("2026-07-10T06:00:00Z");
        List<TelemetryRaw> raws = List.of(
                new TelemetryRaw(m0.plusSeconds(10), "TSN-1", ch, "TOP_OIL", 60.0, "Good", null),
                new TelemetryRaw(m0.plusSeconds(30), "TSN-1", ch, "TOP_OIL", 62.0, "Good", null),
                new TelemetryRaw(m0.plusSeconds(40), "TSN-1", ch, "TOP_OIL", 200.0, "Good", null),
                new TelemetryRaw(m0.plusSeconds(50), "TSN-1", ch, "TOP_OIL", 61.0, "Bad_SensorFailure", null),
                new TelemetryRaw(m0.plusSeconds(70), "TSN-1", ch, "TOP_OIL", 61.5, "Good", null));
        try (KafkaProducer<String, String> p = producer()) {
            for (TelemetryRaw r : raws) {
                p.send(new ProducerRecord<>(Topics.TELEMETRY_RAW, r.equipmentId(), KafkaJson.write(r))).get();
            }
        }

        Properties c = new Properties();
        c.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, TestInfra.KAFKA.getBootstrapServers());
        c.put(ConsumerConfig.GROUP_ID_CONFIG, "it-" + UUID.randomUUID());
        c.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        c.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        c.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        TelemetryValid minute0 = null;
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(c)) {
            consumer.subscribe(List.of(Topics.TELEMETRY_VALID));
            long end = System.currentTimeMillis() + 60_000;
            while (minute0 == null && System.currentTimeMillis() < end) {
                for (ConsumerRecord<String, String> rec : consumer.poll(Duration.ofMillis(500))) {
                    TelemetryValid v = KafkaJson.read(rec.value(), TelemetryValid.class);
                    if ("TSN-1".equals(v.equipmentId()) && "TOP_OIL".equals(v.parameterCode()) && m0.equals(v.ts())) {
                        assertEquals("TSN-1", rec.key());
                        minute0 = v;
                    }
                }
            }
        }
        assertNotNull(minute0, "telemetry.valid for minute 06:00");
        assertEquals("valid", minute0.validity());
        assertEquals(61.0, minute0.value(), 1e-9);

        TestInfra.await("5 measurement rows", 30_000, () -> jdbc.queryForObject(
                "SELECT count(*) FROM measurement WHERE channel_id = ? AND ts >= ? AND ts < ?", Integer.class, ch,
                java.sql.Timestamp.from(m0), java.sql.Timestamp.from(m0.plusSeconds(120))) == 5);
        Map<String, Object> range = jdbc.queryForMap("""
                SELECT m.validity, r.code FROM measurement m JOIN invalid_reason r ON r.id = m.reason_id
                WHERE m.channel_id = ? AND m.ts = ?""", ch, java.sql.Timestamp.from(m0.plusSeconds(40)));
        assertEquals("invalid", range.get("validity"));
        assertEquals("RANGE", range.get("code"));
        assertEquals("OPC_STATUS", jdbc.queryForObject("""
                SELECT r.code FROM measurement m JOIN invalid_reason r ON r.id = m.reason_id
                WHERE m.channel_id = ? AND m.ts = ?""", String.class, ch, java.sql.Timestamp.from(m0.plusSeconds(50))));

        // REST with a JWT; without a token -> 401
        RestClient rest = RestClient.builder().baseUrl("http://localhost:" + port).build();
        String token = jwt.issue("engineer", "ENGINEER", 3);
        String body = rest.get().uri("/api/processing/measurements?equipmentId=TSN-1&parameterCode=TOP_OIL&limit=10")
                .header("Authorization", "Bearer " + token).retrieve().body(String.class);
        assertTrue(body.contains("\"reasonCode\":\"RANGE\""), body);
        HttpClientErrorException e = assertThrows(HttpClientErrorException.class,
                () -> rest.get().uri("/api/processing/validity-rules").retrieve().body(String.class));
        assertEquals(401, e.getStatusCode().value());
        HttpClientErrorException forbidden = assertThrows(HttpClientErrorException.class,
                () -> rest.put().uri("/api/processing/validity-rules/1")
                        .header("Authorization", "Bearer " + jwt.issue("operator", "OPERATOR", 2))
                        .header("Content-Type", "application/json").body("{\"minValue\":0,\"maxValue\":1}")
                        .retrieve().body(String.class));
        assertEquals(403, forbidden.getStatusCode().value());
    }

    @Test
    void eventIsStored() throws Exception {
        int ch = channel("TSN-2", "EVENT");
        String text = "{\"type\":\"SHORT_CIRCUIT\",\"ts\":\"2026-07-10T08:15:00Z\",\"current\":19245.0,\"durationS\":0.3}";
        TelemetryRaw raw = new TelemetryRaw(Instant.parse("2026-07-10T08:15:01Z"), "TSN-2", ch, "EVENT", null, "Good", text);
        try (KafkaProducer<String, String> p = producer()) {
            p.send(new ProducerRecord<>(Topics.TELEMETRY_RAW, "TSN-2", KafkaJson.write(raw))).get();
        }
        TestInfra.await("event row", 30_000, () -> jdbc.queryForObject("""
                SELECT count(*) FROM event ev JOIN event_type t ON t.id = ev.event_type_id
                JOIN equipment e ON e.id = ev.equipment_id
                WHERE e.code = 'TSN-2' AND t.code = 'SHORT_CIRCUIT' AND ev.value = 19245.0
                  AND ev.ts = TIMESTAMPTZ '2026-07-10 08:15:00+00'""", Integer.class) == 1);
    }

    @Test
    void humidity80GivesRemarkToTestService() throws Exception {
        Integer protocolId = jdbc.queryForObject("""
                INSERT INTO protocol (equipment_test_type_id, instrument_id, number, test_date, created_by)
                SELECT ett.id, i.id, 'IT-' || floor(random() * 1e9)::text, CURRENT_DATE, u.id
                FROM equipment_test_type ett
                JOIN equipment e ON e.id = ett.equipment_id
                JOIN test_type tt ON tt.id = ett.test_type_id
                JOIN instrument i ON i.serial_no = 'MIC2510-04417'
                JOIN app_user u ON u.login = 'lab'
                WHERE e.code = 'TSN-1' AND tt.code = 'INSULATION_RESISTANCE'
                RETURNING id""", Integer.class);
        TestResultsMessage msg = new TestResultsMessage(protocolId, "TSN-1", "INSULATION_RESISTANCE",
                List.of(new TestResultsMessage.Result("INSULATION_R", 1500.0, "MOhm")),
                List.of(new TestResultsMessage.Condition("INSULATION_TEMP", 18.0),
                        new TestResultsMessage.Condition("AIR_HUMIDITY", 80.0)));
        try (KafkaProducer<String, String> p = producer()) {
            p.send(new ProducerRecord<>(Topics.TESTS_RESULTS, "TSN-1", KafkaJson.write(msg))).get();
        }
        String call = null;
        long end = System.currentTimeMillis() + 60_000;
        while (System.currentTimeMillis() < end) {
            String s = VALIDATIONS.poll(1, TimeUnit.SECONDS);
            if (s != null && s.startsWith("/internal/protocols/" + protocolId + "/validation ")) {
                call = s;
                break;
            }
        }
        assertNotNull(call, "validation callback");
        assertTrue(call.contains("\"ok\":false"), call);
        assertTrue(call.contains("\"reasonCode\":\"TEST_CONDITIONS\""), call);
        assertTrue(call.contains("Относительная влажность 80 % выше допустимой 70 %"), call);
    }
}
