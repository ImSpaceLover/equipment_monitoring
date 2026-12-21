package ru.electroshop.monitoring.diagnostics;

import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.test.utils.ContainerTestUtils;
import org.springframework.messaging.converter.ByteArrayMessageConverter;
import org.springframework.messaging.simp.stomp.StompFrameHandler;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ru.electroshop.monitoring.common.kafka.KafkaJson;
import ru.electroshop.monitoring.common.kafka.Topics;
import ru.electroshop.monitoring.common.messages.MlResidual;
import ru.electroshop.monitoring.common.messages.TelemetryValid;
import ru.electroshop.monitoring.common.messages.ThermalCalc;
import ru.electroshop.monitoring.common.security.JwtService;
import tools.jackson.databind.JsonNode;

import java.lang.reflect.Type;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * telemetry.valid with high load (K = 1.3, hot ambient) -> calc_value rows, thermal.calc, THETA_H warning (alerts,
 * /topic/warnings), REST cards/explain/ack, ML residual warning. TimescaleDB + Kafka in Testcontainers.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class DiagnosticsIT {
    static final String SECRET = "integration-test-secret-integration-test-secret";
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
            DockerImageName.parse("timescale/timescaledb:latest-pg16").asCompatibleSubstituteFor("postgres"))
            .withDatabaseName("monitoring").withUsername("monitoring").withPassword("monitoring");
    static final KafkaContainer KAFKA = new KafkaContainer(DockerImageName.parse("apache/kafka:4.1.1"));

    static {
        POSTGRES.start();
        KAFKA.start();
        try (Connection c = DriverManager.getConnection(POSTGRES.getJdbcUrl(), "monitoring", "monitoring")) {
            // see db/init: the image pre-installs TimescaleDB into public; it is re-created in schema monitoring
            c.createStatement().execute("DROP EXTENSION IF EXISTS timescaledb");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), "monitoring", "monitoring")
                .schemas("public")
                .locations("filesystem:../db/migration", "filesystem:../db/callbacks")
                .load().migrate();
        try (AdminClient admin = AdminClient.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG,
                KAFKA.getBootstrapServers()))) {
            admin.createTopics(List.of(Topics.TELEMETRY_VALID, Topics.THERMAL_CALC, Topics.ALERTS,
                    Topics.ML_RESIDUAL, Topics.SYSTEM_HEALTH, Topics.NOTIFICATIONS, Topics.AUDIT).stream()
                    .map(t -> new NewTopic(t, 1, (short) 1)).toList()).all().get(30, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl() + "&currentSchema=monitoring");
        r.add("spring.datasource.username", () -> "monitoring");
        r.add("spring.datasource.password", () -> "monitoring");
        r.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        r.add("jwt.secret", () -> SECRET);
    }

    @AfterAll
    static void stop() {
        KAFKA.stop();
        POSTGRES.stop();
    }

    @LocalServerPort
    int port;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    KafkaListenerEndpointRegistry registry;
    @Autowired
    JwtService jwt;

    final HttpClient http = HttpClient.newHttpClient();

    @Test
    void highLoadProducesCalcValuesWarningAndThermalCalc() throws Exception {
        for (String id : List.of("diag-telemetry", "diag-ml", "diag-health", "diag-notifications")) {
            ContainerTestUtils.waitForAssignment(registry.getListenerContainer(id), 1);
        }
        // STOMP subscriber
        List<String> wsTelemetry = new CopyOnWriteArrayList<>();
        List<String> wsWarnings = new CopyOnWriteArrayList<>();
        WebSocketStompClient stomp = new WebSocketStompClient(new StandardWebSocketClient());
        stomp.setMessageConverter(new ByteArrayMessageConverter() {
            {
                addSupportedMimeTypes(org.springframework.util.MimeTypeUtils.APPLICATION_JSON);
            }
        });
        StompSession session = stomp.connectAsync("ws://localhost:" + port + "/ws", new StompSessionHandlerAdapter() {
        }).get(10, TimeUnit.SECONDS);
        session.subscribe("/topic/telemetry/TSN-1", collector(wsTelemetry));
        session.subscribe("/topic/warnings", collector(wsWarnings));
        List<String> wsHealth = new CopyOnWriteArrayList<>();
        session.subscribe("/topic/health", collector(wsHealth));
        session.subscribe("/topic/notifications", collector(wsHealth));
        Thread.sleep(500);

        Properties cp = new Properties();
        cp.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        cp.put(ConsumerConfig.GROUP_ID_CONFIG, "it-" + System.nanoTime());
        cp.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        cp.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        cp.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        Properties pp = new Properties();
        pp.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        pp.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        pp.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class);

        Instant t0 = Instant.parse("2026-07-10T12:00:00Z");
        double rated = 1924.5;
        try (KafkaProducer<String, String> producer = new KafkaProducer<>(pp);
             KafkaConsumer<String, String> consumer = new KafkaConsumer<>(cp)) {
            consumer.subscribe(List.of(Topics.THERMAL_CALC, Topics.ALERTS));
            for (int i = 0; i < 6; i++) {
                Instant ts = t0.plusSeconds(60L * i);
                send(producer, new TelemetryValid(ts, "TSN-1", "I_HV", 1.3 * rated, "valid", null, false));
                send(producer, new TelemetryValid(ts, "TSN-1", "AMBIENT", 38.0, "valid", null, false));
                // last minute: TOP_OIL invalid -> calculated source
                send(producer, i < 5
                        ? new TelemetryValid(ts, "TSN-1", "TOP_OIL", 90.0, "valid", null, false)
                        : new TelemetryValid(ts, "TSN-1", "TOP_OIL", null, "invalid", "STUCK", false));
            }
            producer.send(new ProducerRecord<>(Topics.SYSTEM_HEALTH, "TSN-1",
                    "{\"ts\":\"2026-12-14T00:00:00Z\",\"source\":\"collector\",\"kind\":\"NO_DATA\",\"channelId\":3}"));
            producer.send(new ProducerRecord<>(Topics.NOTIFICATIONS, "TSN-1",
                    "{\"ts\":\"2026-12-14T00:00:00Z\",\"equipmentId\":\"TSN-1\",\"kind\":\"OVERDUE\"}"));
            producer.flush();

            awaitTrue(() -> count("""
                    SELECT count(*) FROM calc_value cv JOIN equipment_parameter ep ON ep.id = cv.equipment_parameter_id
                    JOIN parameter p ON p.id = ep.parameter_id JOIN equipment e ON e.id = ep.equipment_id
                    JOIN method m ON m.id = cv.method_id
                    WHERE e.code = 'TSN-1' AND m.code = 'IEC60076_7_DIFF'
                    """) >= 36, "calc_value rows");
            Double thetaH = jdbc.queryForObject("""
                    SELECT cv.value FROM calc_value cv JOIN equipment_parameter ep ON ep.id = cv.equipment_parameter_id
                    JOIN parameter p ON p.id = ep.parameter_id JOIN equipment e ON e.id = ep.equipment_id
                    WHERE e.code = 'TSN-1' AND p.code = 'THETA_H' AND cv.ts = ?
                    """, Double.class, java.sql.Timestamp.from(t0));
            assertThat(thetaH).isGreaterThan(110.0);

            awaitTrue(() -> count("""
                    SELECT count(*) FROM warning w JOIN rule r ON r.id = w.rule_id JOIN parameter p ON p.id = r.parameter_id
                    JOIN equipment e ON e.id = w.equipment_id
                    WHERE e.code = 'TSN-1' AND p.code = 'THETA_H' AND w.source = 'rule' AND w.status = 'active'
                    """) == 1, "THETA_H warning");
            Map<String, Object> w = jdbc.queryForMap("""
                    SELECT w.id, w.level, w.raised_at, w.hold_until FROM warning w JOIN rule r ON r.id = w.rule_id
                    JOIN parameter p ON p.id = r.parameter_id WHERE p.code = 'THETA_H'
                    """);
            assertThat(((Number) w.get("level")).intValue()).isEqualTo(4); // ~127 degC >= 120
            assertThat(((java.sql.Timestamp) w.get("raised_at")).toInstant()).isEqualTo(t0); // model time

            // Kafka thermal.calc and alerts
            List<ConsumerRecord<String, String>> records = new java.util.ArrayList<>();
            long deadline = System.currentTimeMillis() + 20000;
            while (System.currentTimeMillis() < deadline
                    && (records.stream().filter(r -> r.topic().equals(Topics.THERMAL_CALC)).count() < 6
                    || records.stream().noneMatch(r -> r.topic().equals(Topics.ALERTS)))) {
                consumer.poll(Duration.ofMillis(500)).forEach(records::add);
            }
            List<ThermalCalc> calcs = records.stream().filter(r -> r.topic().equals(Topics.THERMAL_CALC))
                    .map(r -> KafkaJson.read(r.value(), ThermalCalc.class)).toList();
            assertThat(calcs).hasSizeGreaterThanOrEqualTo(6);
            assertThat(calcs.get(0).equipmentId()).isEqualTo("TSN-1");
            assertThat(calcs.get(0).thetaOSource()).isEqualTo("measured");
            assertThat(calcs.get(0).thetaO()).isEqualTo(90.0);
            assertThat(calcs.get(0).k()).isCloseTo(1.3, org.assertj.core.data.Offset.offset(1e-9));
            assertThat(calcs.get(5).thetaOSource()).isEqualTo("calculated");
            // calculated top oil (~103 degC at K = 1.3, 38 degC) also raises a TOP_OIL warning
            assertThat(calcs.get(5).thetaO()).isGreaterThan(101.0);
            assertThat(records.stream().filter(r -> r.topic().equals(Topics.ALERTS)).map(ConsumerRecord::value))
                    .anyMatch(v -> v.contains("\"ruleCode\":\"THETA_H\"") && v.contains("\"level\":4"));
        }

        // WebSocket payloads
        try {
            awaitTrue(() -> wsTelemetry.stream().anyMatch(s -> s.contains("\"type\":\"thermal\""))
                    && wsTelemetry.stream().anyMatch(s -> s.contains("\"type\":\"telemetry\""))
                    && wsWarnings.stream().anyMatch(s -> s.contains("\"ruleCode\":\"THETA_H\""))
                    && wsHealth.stream().anyMatch(s -> s.contains("NO_DATA"))
                    && wsHealth.stream().anyMatch(s -> s.contains("OVERDUE")), "STOMP messages");
        } catch (AssertionError e) {
            throw new AssertionError("STOMP: telemetry=" + wsTelemetry.size() + " warnings=" + wsWarnings.size()
                    + " health=" + wsHealth, e);
        }
        assertThat(wsTelemetry).allMatch(s -> s.startsWith("{\"type\":"));

        // REST
        String engineer = jwt.issue("engineer", "ENGINEER", userId("engineer"));
        String operator = jwt.issue("operator", "OPERATOR", userId("operator"));
        String lab = jwt.issue("lab", "LAB", userId("lab"));
        HttpResponse<String> cards = get("/api/diagnostics/equipment", engineer);
        assertThat(cards.statusCode()).isEqualTo(200);
        JsonNode list = KafkaJson.MAPPER.readTree(cards.body());
        JsonNode tsn1 = null;
        for (JsonNode n : list) {
            if ("TSN-1".equals(n.get("code").asString())) {
                tsn1 = n;
            }
        }
        assertThat(tsn1).isNotNull();
        assertThat(tsn1.get("thetaH").asDouble()).isGreaterThan(110);
        assertThat(tsn1.get("warningLevel").asInt()).isEqualTo(4);
        assertThat(tsn1.get("thetaOSource").asString()).isEqualTo("calculated");

        assertThat(get("/api/diagnostics/equipment", null).statusCode()).isEqualTo(401);

        HttpResponse<String> explain = get("/api/diagnostics/thermal/TSN-1/explain", engineer);
        assertThat(explain.statusCode()).isEqualTo(200);
        assertThat(explain.body()).contains("IEC 60076-7:2018, 8.2.3").contains("D_theta_o").contains("\"source\":\"memory\"");
        HttpResponse<String> explainOld = get("/api/diagnostics/thermal/TSN-1/explain?ts=" + t0, engineer);
        assertThat(explainOld.statusCode()).isEqualTo(200);
        assertThat(explainOld.body()).contains("\"thetaOSource\":\"measured\"");

        HttpResponse<String> hist = get("/api/diagnostics/thermal/TSN-1/history?hours=1", engineer);
        assertThat(hist.statusCode()).isEqualTo(200);
        JsonNode points = KafkaJson.MAPPER.readTree(hist.body()).get("points");
        assertThat(points.size()).isEqualTo(6);
        assertThat(points.get(0).get("thetaH").asDouble()).isGreaterThan(110);

        long warningId = ((Number) jdbc.queryForMap("SELECT w.id FROM warning w "
                + "JOIN rule r ON r.id = w.rule_id JOIN parameter p ON p.id = r.parameter_id WHERE p.code = 'THETA_H'")
                .get("id")).longValue();
        assertThat(post("/api/diagnostics/warnings/" + warningId + "/ack", lab).statusCode()).isEqualTo(403);
        HttpResponse<String> ack = post("/api/diagnostics/warnings/" + warningId + "/ack", operator);
        assertThat(ack.statusCode()).isEqualTo(200);
        assertThat(ack.body()).contains("\"status\":\"acknowledged\"").contains("\"ackUser\":\"operator\"");
        HttpResponse<String> acked = get("/api/diagnostics/warnings?status=acknowledged&equipmentId=TSN-1", lab);
        assertThat(acked.body()).contains("\"id\":" + warningId).contains("\"setpoint\":120");

        assertThat(get("/api/diagnostics/rules", lab).body()).contains("ML_RESIDUAL_LEVEL");
        assertThat(get("/api/diagnostics/methods", lab).body()).contains("IEC60076_7_DIFF");
        assertThat(get("/api/diagnostics/regulations", lab).body()).contains("IEC 60076-7:2018");

        // ML residual -> ML_PREDICTED / ML_RESIDUAL_LEVEL + 'ml' warning with the active model
        jdbc.update("""
                INSERT INTO ml_model (equipment_id, method_id, version, fit_threshold, is_active)
                SELECT e.id, m.id, 'it-1', 1.5, true FROM equipment e, method m
                WHERE e.code = 'TSN-1' AND m.code = 'ML_TOPOIL'
                """);
        try (KafkaProducer<String, String> producer = new KafkaProducer<>(pp)) {
            MlResidual r = new MlResidual(t0, "TSN-1", "it-1", 80.0, 86.0, 6.0, 1.5, 2);
            producer.send(new ProducerRecord<>(Topics.ML_RESIDUAL, "TSN-1", KafkaJson.write(r))).get();
        }
        awaitTrue(() -> count("SELECT count(*) FROM warning WHERE source = 'ml' AND ml_model_id IS NOT NULL "
                + "AND level = 2 AND status = 'active'") == 1, "ML warning");
        assertThat(count("""
                SELECT count(*) FROM calc_value cv JOIN method m ON m.id = cv.method_id WHERE m.code = 'ML_TOPOIL'
                """)).isEqualTo(2);
        HttpResponse<String> mlHist = get("/api/diagnostics/ml/TSN-1/history?hours=6", engineer);
        assertThat(mlHist.body()).contains("\"predicted\":80.0").contains("\"level\":2");
        // a whole year: bucketed (<= ~2000 points), the level of a bucket is the highest one in it
        HttpResponse<String> mlYear = get("/api/diagnostics/ml/TSN-1/history?from=2026-01-01T00:00:00Z"
                + "&to=2027-01-01T00:00:00Z", engineer);
        assertThat(mlYear.statusCode()).isEqualTo(200);
        JsonNode yearPoints = KafkaJson.MAPPER.readTree(mlYear.body()).get("points");
        assertThat(yearPoints.size()).isEqualTo(1);
        assertThat(yearPoints.get(0).get("level").asInt()).isEqualTo(2);

        // data extent (model time) for the full history views; DEMO reads diagnostics but cannot acknowledge
        String demo = jwt.issue("demo", "DEMO", userId("demo"));
        HttpResponse<String> extent = get("/api/diagnostics/thermal/TSN-1/extent", demo);
        assertThat(extent.statusCode()).isEqualTo(200);
        JsonNode ext = KafkaJson.MAPPER.readTree(extent.body());
        assertThat(ext.get("equipmentId").asString()).isEqualTo("TSN-1");
        assertThat(Instant.parse(ext.get("from").asString())).isEqualTo(t0);
        assertThat(Instant.parse(ext.get("to").asString())).isEqualTo(t0.plusSeconds(300));
        assertThat(Instant.parse(ext.get("mlFrom").asString())).isEqualTo(t0);
        assertThat(Instant.parse(ext.get("mlTo").asString())).isEqualTo(t0);
        JsonNode ext2 = KafkaJson.MAPPER.readTree(get("/api/diagnostics/thermal/TSN-2/extent", demo).body());
        assertThat(ext2.get("from").isNull()).isTrue();
        assertThat(ext2.get("mlTo").isNull()).isTrue();
        assertThat(get("/api/diagnostics/thermal/NOPE/extent", demo).statusCode()).isEqualTo(404);
        HttpResponse<String> all = get("/api/diagnostics/warnings?status=all&equipmentId=TSN-1"
                + "&from=2026-01-01T00:00:00Z&to=2027-01-01T00:00:00Z&limit=5000", demo);
        assertThat(all.statusCode()).isEqualTo(200);
        assertThat(KafkaJson.MAPPER.readTree(all.body()).size()).isGreaterThanOrEqualTo(2);
        assertThat(post("/api/diagnostics/warnings/" + warningId + "/ack", demo).statusCode()).isEqualTo(403);
        awaitTrue(() -> wsTelemetry.stream().anyMatch(s -> s.contains("\"type\":\"ml\"")), "STOMP ml");

        // Acknowledgement changes the active queue and the card, not the measured ML deviation.
        for (Long other : jdbc.queryForList("SELECT id FROM warning WHERE status='active' AND source <> 'ml'", Long.class)) {
            assertThat(post("/api/diagnostics/warnings/" + other + "/ack", engineer).statusCode()).isEqualTo(200);
        }
        long mlId = jdbc.queryForObject("SELECT id FROM warning WHERE source = 'ml'", Long.class);
        String ackPath = "/api/diagnostics/warnings/" + mlId + "/ack";
        assertThat(post(ackPath + "?expectedLevel=1", engineer).statusCode()).isEqualTo(409);
        assertThat(post(ackPath + "?expectedLevel=2", engineer).body()).contains("\"ackUser\":\"engineer\"");
        assertThat(post(ackPath, operator).body()).contains("\"ackUser\":\"engineer\"");
        assertThat(get("/api/diagnostics/warnings?status=active", engineer).body()).doesNotContain("\"source\":\"ml\"");
        assertThat(get("/api/diagnostics/warnings?status=acknowledged", engineer).body()).contains("\"source\":\"ml\"");
        for (JsonNode card : KafkaJson.MAPPER.readTree(get("/api/diagnostics/equipment", engineer).body())) {
            if ("TSN-1".equals(card.get("code").asString())) {
                assertThat(card.get("warningLevel").asInt()).isZero();
                assertThat(card.get("ml").get("level").asInt()).isEqualTo(2);
            }
        }
        try (KafkaProducer<String, String> producer = new KafkaProducer<>(pp)) {
            MlResidual higher = new MlResidual(t0.plusSeconds(3600), "TSN-1", "it-1", 80.0, 87.0, 7.0, 1.5, 3);
            producer.send(new ProducerRecord<>(Topics.ML_RESIDUAL, "TSN-1", KafkaJson.write(higher))).get();
        }
        awaitTrue(() -> count("SELECT count(*) FROM warning WHERE source='ml' AND status='active' "
                + "AND level=3 AND ack_at IS NULL AND ack_user_id IS NULL") == 1, "ML escalation");

        HttpResponse<String> put = send(HttpRequest.newBuilder(uri("/api/diagnostics/rules/1"))
                .header("Authorization", "Bearer " + engineer).header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString("{\"threshold\":111}")).build());
        assertThat(put.statusCode()).isEqualTo(200);
        assertThat(put.body()).contains("\"threshold\":111");
        session.disconnect();
        stomp.stop();
    }

    private static StompFrameHandler collector(List<String> sink) {
        return new StompFrameHandler() {
            @Override
            public Type getPayloadType(StompHeaders headers) {
                return byte[].class;
            }

            @Override
            public void handleFrame(StompHeaders headers, Object payload) {
                sink.add(new String((byte[]) payload, StandardCharsets.UTF_8));
            }
        };
    }

    private static void send(KafkaProducer<String, String> p, TelemetryValid v) {
        p.send(new ProducerRecord<>(Topics.TELEMETRY_VALID, v.equipmentId(), KafkaJson.write(v)));
    }

    private Integer userId(String login) {
        return jdbc.queryForObject("SELECT id FROM app_user WHERE login = ?", Integer.class, login);
    }

    private long count(String sql) {
        Long c = jdbc.queryForObject(sql, Long.class);
        return c == null ? 0 : c;
    }

    private static void awaitTrue(BooleanSupplier cond, String what) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 30000;
        while (System.currentTimeMillis() < deadline) {
            if (cond.getAsBoolean()) {
                return;
            }
            Thread.sleep(200);
        }
        throw new AssertionError("timeout waiting for " + what);
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }

    private HttpResponse<String> get(String path, String token) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(uri(path)).GET();
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        return send(b.build());
    }

    private HttpResponse<String> post(String path, String token) throws Exception {
        return send(HttpRequest.newBuilder(uri(path)).header("Authorization", "Bearer " + token)
                .POST(HttpRequest.BodyPublishers.noBody()).build());
    }

    private HttpResponse<String> send(HttpRequest r) throws Exception {
        return http.send(r, HttpResponse.BodyHandlers.ofString());
    }
}
