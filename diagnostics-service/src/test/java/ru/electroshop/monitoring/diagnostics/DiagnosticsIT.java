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
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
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
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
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
    @Order(1)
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

    /**
     * Cobalt monitor read model on controlled TSN-2 fixtures (watermark 10 July 2026 12:00 MSK = 09:00Z): exact
     * half-open bounds, mixed validity, oil fallback, event coverage, K denominator change, ML evidence with Kafka
     * replay, counts of more than 500 open warnings, validation errors and roles. Runs after the first test (its
     * TSN-1 rows write no measurement, so they do not move the watermark).
     */
    @Test
    @Order(2)
    void monitorReadModel() throws Exception {
        String engineer = jwt.issue("engineer", "ENGINEER", userId("engineer"));
        String admin = jwt.issue("admin", "ADMIN", userId("admin"));
        int eq2 = jdbc.queryForObject("SELECT id FROM equipment WHERE code = 'TSN-2'", Integer.class);
        int invalidReason = jdbc.queryForObject("SELECT id FROM invalid_reason WHERE code = 'RANGE'", Integer.class);
        int oil = channel("TOP_OIL");
        int ambient = channel("AMBIENT");
        int iHv = channel("I_HV");
        int fans = channel("FANS_ON");
        Instant d = Instant.parse("2026-07-10T00:00:00Z");

        // T08: samples at 05:59, 06:00, 11:59 and 12:00 MSK of the previous day
        Instant y = Instant.parse("2026-07-09T00:00:00Z");
        sample(ambient, y.plusSeconds(2 * 3600 + 59 * 60), 1.0, "valid", null);
        sample(ambient, y.plusSeconds(3 * 3600), 2.0, "valid", null);
        sample(ambient, y.plusSeconds(8 * 3600 + 59 * 60), 3.0, "valid", null);
        sample(ambient, y.plusSeconds(9 * 3600), 4.0, "valid", null);
        // mixed validity of TOP_OIL: 08:50 / 08:51 valid (two samples in 08:51), 08:52 invalid, 08:53 restored;
        // 08:55 / 08:56 restored only, 08:59 invalid (-> live fallback to the thermal estimate)
        Instant m850 = d.plusSeconds(8 * 3600 + 50 * 60);
        sample(oil, m850, 70.0, "valid", null);
        sample(oil, m850.plusSeconds(60), 71.0, "valid", null);
        sample(oil, m850.plusSeconds(90), 73.0, "valid", null);
        sample(oil, m850.plusSeconds(120), null, "invalid", invalidReason);
        sample(oil, m850.plusSeconds(180), 69.0, "restored", null);
        sample(oil, m850.plusSeconds(300), 68.0, "restored", null);
        sample(oil, m850.plusSeconds(360), 68.4, "restored", null);
        sample(oil, m850.plusSeconds(540), null, "invalid", invalidReason);
        insertCalc("THETA_O_CALC", "IEC60076_7_DIFF", m850.plusSeconds(540), 69.7);
        // K: the rated HV current changes from 1924.5 to 1000 A at 08:00 (passport change)
        jdbc.update("""
                UPDATE parameter_value SET valid_to = ? WHERE valid_to IS NULL AND equipment_parameter_id =
                  (SELECT ep.id FROM equipment_parameter ep JOIN parameter p ON p.id = ep.parameter_id
                   WHERE ep.equipment_id = ? AND p.code = 'RATED_CURRENT_HV')
                """, java.sql.Timestamp.from(d.plusSeconds(8 * 3600)), eq2);
        jdbc.update("""
                INSERT INTO parameter_value (equipment_parameter_id, value_num, valid_from, source)
                SELECT ep.id, 1000, ?, 'protocol' FROM equipment_parameter ep JOIN parameter p ON p.id = ep.parameter_id
                WHERE ep.equipment_id = ? AND p.code = 'RATED_CURRENT_HV'
                """, java.sql.Timestamp.from(d.plusSeconds(8 * 3600)), eq2);
        Instant m758 = d.plusSeconds(7 * 3600 + 58 * 60);
        sample(iHv, m758, 1924.5, "valid", null);
        sample(iHv, m758.plusSeconds(60), 1924.5, "valid", null);
        sample(iHv, m758.plusSeconds(120), 1000.0, "valid", null);
        sample(iHv, m758.plusSeconds(180), 1500.0, "valid", null);
        // fans every minute 08:00-08:59 (event-feed heartbeat of the hour), switched on at 08:30
        for (int i = 0; i < 60; i++) {
            sample(fans, d.plusSeconds(8 * 3600 + 60L * i), i < 30 ? 0.0 : 1.0, "valid", null);
        }
        // two events exactly on 15-minute bucket boundaries
        for (int minute : new int[]{15, 30}) {
            jdbc.update("""
                    INSERT INTO event (equipment_id, event_type_id, ts, value)
                    SELECT ?, t.id, ?, 19245 FROM event_type t WHERE t.code = 'SHORT_CIRCUIT'
                    """, eq2, java.sql.Timestamp.from(d.plusSeconds(8 * 3600 + 60L * minute)));
        }
        // legacy ML hour 06:00 (before ml_evidence): only calc_value
        insertCalc("ML_PREDICTED", "ML_TOPOIL", d.plusSeconds(6 * 3600), 68.5);
        insertCalc("ML_RESIDUAL_LEVEL", "ML_TOPOIL", d.plusSeconds(6 * 3600), 0);

        // ML evidence through Kafka: 07:00 (new producer, sent twice = replay), 08:00 from an old producer
        jdbc.update("""
                INSERT INTO ml_model (equipment_id, method_id, version, fit_threshold, is_active)
                SELECT ?, m.id, 'it-2', 0.8, true FROM method m WHERE m.code = 'ML_TOPOIL'
                """, eq2);
        Properties pp = new Properties();
        pp.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        pp.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        pp.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        Instant h7 = d.plusSeconds(7 * 3600);
        MlResidual r7 = new MlResidual(h7, "TSN-2", "it-2", 69.98, 71.4, 1.42, 0.8, 2, 1, 5, false);
        try (KafkaProducer<String, String> producer = new KafkaProducer<>(pp)) {
            producer.send(new ProducerRecord<>(Topics.ML_RESIDUAL, "TSN-2", KafkaJson.write(r7))).get();
            producer.send(new ProducerRecord<>(Topics.ML_RESIDUAL, "TSN-2", KafkaJson.write(r7))).get();
            producer.send(new ProducerRecord<>(Topics.ML_RESIDUAL, "TSN-2", """
                    {"ts":"2026-07-10T08:00:00Z","equipmentId":"TSN-2","modelVersion":"it-2","predicted":70.1,
                     "measured":70.6,"E":0.5,"fit":0.8,"level":2}""")).get();
        }
        awaitTrue(() -> count("SELECT count(*) FROM ml_evidence WHERE equipment_id = " + eq2) == 2
                && count("SELECT count(*) FROM calc_value cv JOIN equipment_parameter ep ON ep.id = "
                + "cv.equipment_parameter_id JOIN method m ON m.id = cv.method_id WHERE m.code = 'ML_TOPOIL' "
                + "AND ep.equipment_id = " + eq2 + " AND cv.ts >= '2026-07-10T08:00:00Z'") == 2, "ML evidence");
        Thread.sleep(500);
        assertThat(count("SELECT count(*) FROM ml_evidence WHERE equipment_id = " + eq2)).isEqualTo(2); // replay
        Map<String, Object> ev7 = jdbc.queryForMap("SELECT * FROM ml_evidence WHERE equipment_id = ? AND hour_start = ?",
                eq2, java.sql.Timestamp.from(h7));
        assertThat(((Number) ev7.get("exceed_count")).intValue()).isEqualTo(1);
        assertThat(((Number) ev7.get("window_size")).intValue()).isEqualTo(5);
        assertThat(ev7.get("window_continuous")).isEqualTo(false);
        assertThat(jdbc.queryForObject("SELECT exceed_count FROM ml_evidence WHERE equipment_id = ? AND hour_start = ?",
                Integer.class, eq2, java.sql.Timestamp.from(h7.plusSeconds(3600)))).isNull(); // old producer: unknown
        awaitTrue(() -> count("SELECT count(*) FROM warning WHERE source = 'ml' AND equipment_id = " + eq2) == 1,
                "TSN-2 ML warning");
        Map<String, Object> mlWarning = jdbc.queryForMap("SELECT id, evidence_hour, evidence_model_version "
                + "FROM warning WHERE source = 'ml' AND equipment_id = ?", eq2);
        assertThat(((java.sql.Timestamp) mlWarning.get("evidence_hour")).toInstant()).isEqualTo(h7);
        assertThat(mlWarning.get("evidence_model_version")).isEqualTo("it-2");
        long mlWarningId = ((Number) mlWarning.get("id")).longValue();

        // more than 500 open warnings of TSN-2 (list limit 500): counts are aggregated over the complete set
        jdbc.update("""
                INSERT INTO warning (equipment_id, source, rule_id, level, value, raised_at, status)
                SELECT ?, 'rule', r.id, 1, 111, ?::timestamptz + make_interval(secs => g), CASE WHEN g <= 2 THEN 'acknowledged'
                       ELSE 'active' END
                FROM generate_series(1, 503) g
                JOIN rule r ON r.level = 1 JOIN parameter p ON p.id = r.parameter_id AND p.code = 'THETA_H'
                """, eq2, java.sql.Timestamp.from(d));
        long active2 = count("SELECT count(*) FROM warning WHERE status = 'active' AND equipment_id = " + eq2);
        long acked2 = count("SELECT count(*) FROM warning WHERE status = 'acknowledged' AND equipment_id = " + eq2);
        assertThat(active2).isGreaterThan(500);

        // ---- snapshot
        HttpResponse<String> snapResp = get("/api/diagnostics/monitor/snapshot?fields=TOP_OIL,FANS_ON,K,EVENT_COUNT,"
                + "RATED_POWER_MVA,ML_PREDICTED,ML_EXCEED_HOURS,THETA_H", engineer);
        assertThat(snapResp.statusCode()).as(snapResp.body()).isEqualTo(200);
        JsonNode snap = KafkaJson.MAPPER.readTree(snapResp.body());
        assertThat(snap.get("revision").asString()).startsWith("snap-");
        assertThat(Instant.parse(snap.get("modelTo").asString())).isEqualTo(d.plusSeconds(9 * 3600));
        assertThat(snap.get("eventHour").get("from").asString()).isEqualTo("2026-07-10T08:00:00Z");
        assertThat(snap.get("total").asInt()).isEqualTo(2).isEqualTo(snap.get("rows").size());
        assertThat(snap.get("warningsAvailable").asBoolean()).isTrue();
        JsonNode t1 = snap.get("rows").get(0);
        JsonNode t2 = snap.get("rows").get(1);
        assertThat(t1.get("equipmentId").asString()).isEqualTo("TSN-1");
        assertThat(t2.get("equipmentId").asString()).isEqualTo("TSN-2");
        assertThat(t2.get("location").asString()).contains("ячейка 2");
        assertThat(t2.get("activeCount").asLong()).isEqualTo(active2);
        assertThat(t2.get("acknowledgedCount").asLong()).isEqualTo(acked2);
        assertThat(t2.get("maxActiveLevel").asInt()).isEqualTo(2);
        assertThat(t2.get("lastSampleTs").asString()).isEqualTo("2026-07-10T08:59:00Z");
        assertThat(t1.get("lastSampleTs").isNull()).isTrue();
        JsonNode v = t2.get("values");
        assertThat(v.get("TOP_OIL").get("value").asDouble()).isEqualTo(69.7);
        assertThat(v.get("TOP_OIL").get("source").asString()).isEqualTo("thermal");
        assertThat(v.get("TOP_OIL").get("sourceKey").asString()).isEqualTo("THETA_O_CALC");
        assertThat(v.get("TOP_OIL").get("reason").asString()).isEqualTo("no_measurement");
        assertThat(v.get("FANS_ON").get("value").isBoolean()).isTrue();
        assertThat(v.get("FANS_ON").get("value").asBoolean()).isTrue();
        assertThat(v.get("K").get("value").asDouble()).isEqualTo(1.5);
        assertThat(v.get("K").get("stale").asBoolean()).isTrue();
        assertThat(v.get("EVENT_COUNT").get("value").asInt()).isEqualTo(2);
        assertThat(v.get("EVENT_COUNT").get("quality").asString()).isEqualTo("valid");
        assertThat(v.get("RATED_POWER_MVA").get("value").asDouble()).isEqualTo(80.0);
        assertThat(v.get("RATED_POWER_MVA").get("source").asString()).isEqualTo("passport");
        assertThat(v.get("RATED_POWER_MVA").has("effectiveFrom")).isTrue();
        assertThat(v.get("ML_PREDICTED").get("value").asDouble()).isEqualTo(70.1);
        assertThat(v.get("ML_PREDICTED").get("modelVersion").asString()).isEqualTo("it-2");
        assertThat(v.get("ML_PREDICTED").get("to").asString()).isEqualTo("2026-07-10T09:00:00Z");
        assertThat(v.get("ML_EXCEED_HOURS").get("value").isNull()).isTrue();   // old producer: count unknown
        assertThat(v.get("THETA_H").get("value").isNull()).isTrue();
        assertThat(v.get("THETA_H").get("reason").asString()).isEqualTo("not_computed");
        JsonNode e1 = t1.get("values").get("EVENT_COUNT");
        assertThat(e1.get("value").isNull()).isTrue();                          // no feed evidence: no zero
        assertThat(e1.get("reason").asString()).isEqualTo("no_event_coverage");
        assertThat(get("/api/diagnostics/monitor/snapshot", admin).statusCode()).isEqualTo(200);
        assertThat(KafkaJson.MAPPER.readTree(get("/api/diagnostics/monitor/snapshot", engineer).body())
                .get("rows").get(0).get("values").size()).isZero();

        // ---- series
        String seriesPath = "/api/diagnostics/monitor/TSN-2/series";
        JsonNode bounds = postSeries(seriesPath, engineer, """
                {"windows":[{"id":"A","keys":["AMBIENT"],"from":"2026-07-09T03:00:00Z","to":"2026-07-09T09:00:00Z",
                 "stepSeconds":60,"maxPoints":1200}]}""");
        JsonNode bp = bounds.get("series").get(0).get("points");
        assertThat(bp.size()).isEqualTo(360);
        List<String> present = new java.util.ArrayList<>();
        for (JsonNode p : bp) {
            if (!p.get("value").isNull()) {
                present.add(p.get("ts").asString() + "=" + p.get("value").asDouble());
            }
        }
        assertThat(present).containsExactly("2026-07-09T03:00:00Z=2.0", "2026-07-09T08:59:00Z=3.0");
        assertThat(bp.get(1).get("quality").asString()).isEqualTo("missing");

        JsonNode mixed = postSeries(seriesPath, engineer, """
                {"windows":[{"id":"A","keys":["TOP_OIL"],"from":"2026-07-10T08:50:00Z","to":"2026-07-10T09:00:00Z",
                 "stepSeconds":300}]}""");
        JsonNode mp = mixed.get("series").get(0).get("points");
        assertThat(mp.size()).isEqualTo(2);
        assertThat(mp.get(0).get("valid").asInt()).isEqualTo(2);
        assertThat(mp.get(0).get("invalid").asInt()).isEqualTo(1);
        assertThat(mp.get(0).get("restored").asInt()).isEqualTo(1);
        assertThat(mp.get(0).get("expected").asInt()).isEqualTo(5);
        assertThat(mp.get(0).get("quality").asString()).isEqualTo("partial");
        assertThat(mp.get(0).get("value").asDouble()).isEqualTo(71.0);   // mean of minute means 70 and 72
        assertThat(mp.get(0).get("min").asDouble()).isEqualTo(70.0);
        assertThat(mp.get(0).get("max").asDouble()).isEqualTo(72.0);
        assertThat(mp.get(1).get("quality").asString()).isEqualTo("restored");
        assertThat(mp.get(1).get("value").isNull()).isTrue();
        assertThat(mp.get(1).get("restoredValue").asDouble()).isCloseTo(68.2, org.assertj.core.data.Offset.offset(1e-9));
        assertThat(mp.get(1).get("restored").asInt()).isEqualTo(2);

        JsonNode k = postSeries(seriesPath, engineer, """
                {"windows":[{"id":"A","keys":["K"],"from":"2026-07-10T07:58:00Z","to":"2026-07-10T08:02:00Z",
                 "stepSeconds":60}]}""");
        JsonNode kp = k.get("series").get(0).get("points");
        assertThat(kp.size()).isEqualTo(4);
        assertThat(kp.get(0).get("value").asDouble()).isEqualTo(1.0);
        assertThat(kp.get(2).get("value").asDouble()).isEqualTo(1.0);   // 1000 A / new 1000 A
        assertThat(kp.get(3).get("value").asDouble()).isEqualTo(1.5);

        JsonNode ev = postSeries(seriesPath, engineer, """
                {"windows":[{"id":"E","keys":["EVENT_COUNT","FANS_ON"],"from":"2026-07-10T08:00:00Z",
                  "to":"2026-07-10T09:00:00Z","stepSeconds":900},
                 {"id":"L","keys":["EVENT_COUNT"],"from":"2026-07-10T07:00:00Z","to":"2026-07-10T08:00:00Z",
                  "stepSeconds":900},
                 {"id":"N","keys":["EVENT_COUNT"],"from":"2026-07-10T05:00:00Z","to":"2026-07-10T06:00:00Z"}]}""");
        JsonNode evp = ev.get("series").get(0).get("points");
        assertThat(ev.get("series").get(0).get("stat").asString()).isEqualTo("count");
        assertThat(List.of(evp.get(0).get("value").asInt(), evp.get(1).get("value").asInt(),
                evp.get(2).get("value").asInt(), evp.get(3).get("value").asInt())).containsExactly(0, 1, 1, 0);
        JsonNode fp = ev.get("series").get(1).get("points");
        assertThat(fp.get(1).get("value").asDouble()).isEqualTo(0.0);
        assertThat(fp.get(2).get("value").asDouble()).isEqualTo(1.0);
        assertThat(fp.get(2).get("changeCount").asInt()).isEqualTo(1);   // switched on at 08:30
        for (JsonNode p : fp) {
            assertThat(p.get("value").asDouble()).isIn(0.0, 1.0);
        }
        JsonNode lost = ev.get("series").get(2).get("points");
        assertThat(lost.get(0).get("value").isNull()).isTrue();
        assertThat(lost.get(0).get("reason").asString()).isEqualTo("no_event_coverage");
        assertThat(lost.get(3).get("quality").asString()).isEqualTo("partial");   // 07:58, 07:59 sampled
        assertThat(ev.get("series").get(3).get("points").size()).isZero();
        assertThat(ev.get("series").get(3).get("reason").asString()).isEqualTo("no_event_coverage");

        JsonNode mlSeries = postSeries(seriesPath, engineer, """
                {"windows":[{"id":"A","keys":["ML_PREDICTED","ML_EXCEED_HOURS"],"from":"2026-07-10T06:00:00Z",
                  "to":"2026-07-10T09:00:00Z","stepSeconds":3600}]}""");
        JsonNode pred = mlSeries.get("series").get(0).get("points");
        assertThat(pred.size()).isEqualTo(3);
        assertThat(pred.get(0).get("provenance").asString()).isEqualTo("legacy");
        assertThat(pred.get(0).get("value").asDouble()).isEqualTo(68.5);
        assertThat(pred.get(1).get("modelVersion").asString()).isEqualTo("it-2");
        assertThat(pred.get(1).get("E").asDouble()).isEqualTo(1.42);
        assertThat(pred.get(1).get("exceedCount").asInt()).isEqualTo(1);
        assertThat(pred.get(1).get("windowSize").asInt()).isEqualTo(5);
        assertThat(pred.get(1).get("windowContinuous").asBoolean()).isFalse();
        JsonNode cnt = mlSeries.get("series").get(1).get("points");
        assertThat(cnt.get(0).get("value").isNull()).isTrue();            // legacy hour: count unknown
        assertThat(cnt.get(1).get("value").asInt()).isEqualTo(1);
        assertThat(cnt.get(2).get("value").isNull()).isTrue();            // old producer

        // ---- context of a unit without any ML evidence (fresh installation, warm-up): no 500
        jdbc.update("DELETE FROM ml_evidence WHERE equipment_id = (SELECT id FROM equipment WHERE code = 'TSN-1')");
        HttpResponse<String> noEvidence = get("/api/diagnostics/monitor/TSN-1/context", engineer);
        assertThat(noEvidence.statusCode()).as(noEvidence.body()).isEqualTo(200);

        // ---- context: complete counts, keyset pages, linked evidence
        HttpResponse<String> ctxResp = get("/api/diagnostics/monitor/TSN-2/context", engineer);
        assertThat(ctxResp.statusCode()).as(ctxResp.body()).isEqualTo(200);
        JsonNode ctx = KafkaJson.MAPPER.readTree(ctxResp.body());
        assertThat(ctx.get("activeCount").asLong()).isEqualTo(active2);
        assertThat(ctx.get("acknowledgedCount").asLong()).isEqualTo(acked2);
        assertThat(ctx.get("ratedPower").get("value").asDouble()).isEqualTo(80.0);
        assertThat(ctx.get("modelTo").asString()).isEqualTo("2026-07-10T09:00:00Z");
        assertThat(ctx.get("extents").get("TOP_OIL").get("to").asString()).isEqualTo("2026-07-10T09:00:00Z");
        assertThat(ctx.get("extents").get("ML_PREDICTED").get("from").asString()).isEqualTo("2026-07-10T06:00:00Z");
        assertThat(ctx.get("extents").get("THETA_H").isNull()).isTrue();
        assertThat(ctx.get("cadenceSeconds").get("ML_PREDICTED").asInt()).isEqualTo(3600);
        assertThat(ctx.get("warnings").size()).isEqualTo(100);
        assertThat(ctx.get("warnings").get(0).get("id").asLong()).isEqualTo(mlWarningId); // level 2 first
        JsonNode linked = ctx.get("evidence").get(String.valueOf(mlWarningId));
        assertThat(linked.get("hour").asString()).isEqualTo("2026-07-10T07:00:00Z");
        assertThat(linked.get("exceedCount").asInt()).isEqualTo(1);
        assertThat(linked.get("windowContinuous").asBoolean()).isFalse();
        java.util.Set<Long> seen = new java.util.HashSet<>();
        String cursor = null;
        int pages = 0;
        do {
            JsonNode page = KafkaJson.MAPPER.readTree(get("/api/diagnostics/monitor/TSN-2/context?limit=500"
                    + (cursor == null ? "" : "&cursor=" + cursor), engineer).body());
            page.get("warnings").forEach(w -> assertThat(seen.add(w.get("id").asLong())).isTrue());
            cursor = page.get("nextCursor").isNull() ? null : page.get("nextCursor").asString();
            pages++;
        } while (cursor != null && pages < 10);
        assertThat((long) seen.size()).isEqualTo(active2 + acked2);
        assertThat(pages).isEqualTo(2);

        // ---- errors
        HttpResponse<String> unknownKey = get("/api/diagnostics/monitor/snapshot?fields=TOP_OIL,NOPE", engineer);
        assertThat(unknownKey.statusCode()).isEqualTo(400);
        JsonNode uk = KafkaJson.MAPPER.readTree(unknownKey.body());
        assertThat(uk.get("code").asString()).isEqualTo("unknown_key");
        assertThat(uk.get("field").asString()).isEqualTo("fields");
        assertThat(uk.get("correlationId").asString()).isNotBlank();
        HttpResponse<String> reversed = postJson(seriesPath, engineer, """
                {"windows":[{"id":"A","keys":["TOP_OIL"],"from":"2026-07-10T09:00:00Z","to":"2026-07-10T03:00:00Z"}]}""");
        assertThat(reversed.statusCode()).isEqualTo(422);
        assertThat(reversed.body()).contains("\"code\":\"invalid_window\"", "\"field\":\"windows[0].to\"");
        HttpResponse<String> future = postJson(seriesPath, engineer, """
                {"windows":[{"id":"A","keys":["TOP_OIL"],"from":"2026-07-10T03:00:00Z","to":"2026-07-10T09:01:00Z"}]}""");
        assertThat(future.statusCode()).isEqualTo(422);
        assertThat(postJson(seriesPath, engineer, "{\"windows\": [").statusCode()).isEqualTo(400);
        assertThat(postJson(seriesPath, engineer, """
                {"windows":[{"id":"A","keys":["DROP"],"from":"2026-07-10T03:00:00Z","to":"2026-07-10T09:00:00Z"}]}""")
                .body()).contains("unknown_key").doesNotContain("SQL");
        HttpResponse<String> unknownTsn = get("/api/diagnostics/monitor/NOPE/context", engineer);
        assertThat(unknownTsn.statusCode()).isEqualTo(404);
        assertThat(unknownTsn.body()).contains("unknown_equipment");
        assertThat(postJson("/api/diagnostics/monitor/NOPE/series", engineer, """
                {"windows":[{"id":"A","keys":["TOP_OIL"],"from":"2026-07-10T03:00:00Z","to":"2026-07-10T09:00:00Z"}]}""")
                .statusCode()).isEqualTo(404);
        assertThat(get("/api/diagnostics/monitor/TSN-2/context?cursor=%21%21", engineer).statusCode()).isEqualTo(400);

        // ---- roles (ENG-03): the service enforces them as well as the gateway
        for (String role : List.of("OPERATOR", "LAB", "DEMO")) {
            String t = jwt.issue(role.toLowerCase(), role, userId(role.toLowerCase()));
            HttpResponse<String> denied = get("/api/diagnostics/monitor/snapshot", t);
            assertThat(denied.statusCode()).as(role).isEqualTo(403);
            assertThat(postJson(seriesPath, t, "{\"windows\":[]}").statusCode()).as(role).isEqualTo(403);
            assertThat(get("/api/diagnostics/monitor/TSN-2/context", t).statusCode()).as(role).isEqualTo(403);
        }
        assertThat(get("/api/diagnostics/monitor/snapshot", null).statusCode()).isEqualTo(401);
        // existing operator acknowledgement on the original endpoint still works
        String operator = jwt.issue("operator", "OPERATOR", userId("operator"));
        assertThat(post("/api/diagnostics/warnings/" + mlWarningId + "/ack?expectedLevel=2", operator).statusCode())
                .isEqualTo(200);
        JsonNode after = KafkaJson.MAPPER.readTree(get("/api/diagnostics/monitor/TSN-2/context", engineer).body());
        assertThat(after.get("activeCount").asLong()).isEqualTo(active2 - 1);
        assertThat(after.get("acknowledgedCount").asLong()).isEqualTo(acked2 + 1);
    }

    private int channel(String parameterCode) {
        return jdbc.queryForObject("""
                SELECT c.id FROM channel c JOIN equipment_parameter ep ON ep.id = c.equipment_parameter_id
                JOIN parameter p ON p.id = ep.parameter_id JOIN equipment e ON e.id = ep.equipment_id
                WHERE e.code = 'TSN-2' AND p.code = ?
                """, Integer.class, parameterCode);
    }

    private void sample(int channelId, Instant ts, Double value, String validity, Integer reasonId) {
        jdbc.update("INSERT INTO measurement (channel_id, ts, value, validity, reason_id) VALUES (?, ?, ?, ?, ?)",
                channelId, java.sql.Timestamp.from(ts), value, validity, reasonId);
    }

    private void insertCalc(String parameterCode, String methodCode, Instant ts, double value) {
        jdbc.update("""
                INSERT INTO calc_value (equipment_parameter_id, method_id, ts, value)
                SELECT ep.id, m.id, ?, ? FROM equipment_parameter ep JOIN parameter p ON p.id = ep.parameter_id
                JOIN equipment e ON e.id = ep.equipment_id, method m
                WHERE e.code = 'TSN-2' AND p.code = ? AND m.code = ?
                """, java.sql.Timestamp.from(ts), value, parameterCode, methodCode);
    }

    private JsonNode postSeries(String path, String token, String body) throws Exception {
        HttpResponse<String> r = postJson(path, token, body);
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        JsonNode n = KafkaJson.MAPPER.readTree(r.body());
        assertThat(n.get("errors").size()).as(r.body()).isZero();
        return n;
    }

    private HttpResponse<String> postJson(String path, String token, String body) throws Exception {
        return send(HttpRequest.newBuilder(uri(path)).header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build());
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
