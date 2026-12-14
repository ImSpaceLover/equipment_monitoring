package ru.electroshop.monitoring.tests;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestClient;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ru.electroshop.monitoring.common.kafka.KafkaJson;
import ru.electroshop.monitoring.common.messages.TestResultsMessage;
import ru.electroshop.monitoring.common.security.JwtService;
import ru.electroshop.monitoring.tests.service.ProtocolService;
import tools.jackson.databind.JsonNode;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Spec 11: protocol with humidity 80 % -> needs_fix with remark; approval of a valid protocol -> next_date updated.
 * The processing-service callback is simulated by POST /internal/protocols/{id}/validation.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "jwt.secret=integration-test-secret-0123456789abcdef",
        "tests.schedule.initial-delay-ms=3600000"
})
class ProtocolFlowIT {
    static final PostgreSQLContainer DB = new PostgreSQLContainer(
            DockerImageName.parse("timescale/timescaledb:latest-pg16").asCompatibleSubstituteFor("postgres"))
            .withDatabaseName("monitoring").withUsername("monitoring").withPassword("monitoring");
    static final KafkaContainer KAFKA = new KafkaContainer(DockerImageName.parse("apache/kafka:4.1.1"));

    static {
        DB.start();
        KAFKA.start();
        migrate();
    }

    static void migrate() {
        try (Connection c = DriverManager.getConnection(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword());
             Statement s = c.createStatement()) {
            s.execute("DROP EXTENSION IF EXISTS timescaledb");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        Flyway.configure().dataSource(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword())
                .locations("filesystem:../db/migration", "filesystem:../db/callbacks")
                .schemas("public").load().migrate();
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        String url = DB.getJdbcUrl();
        r.add("spring.datasource.url", () -> url + (url.contains("?") ? "&" : "?") + "currentSchema=monitoring");
        r.add("spring.datasource.username", DB::getUsername);
        r.add("spring.datasource.password", DB::getPassword);
        r.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
    }

    @LocalServerPort
    int port;
    @Autowired
    JwtService jwt;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    ProtocolService protocolService;

    static KafkaConsumer<String, String> consumer;

    @BeforeAll
    static void consumer() {
        Properties p = new Properties();
        p.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        p.put(ConsumerConfig.GROUP_ID_CONFIG, "it-" + UUID.randomUUID());
        p.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        p.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        p.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        consumer = new KafkaConsumer<>(p);
        consumer.subscribe(List.of("tests.results"));
    }

    RestClient client(String login, String role) {
        Integer uid = jdbc.queryForObject("SELECT id FROM app_user WHERE login = ?", Integer.class, login);
        return RestClient.builder().baseUrl("http://localhost:" + port)
                .defaultHeader("Authorization", "Bearer " + jwt.issue(login, role, uid))
                .defaultStatusHandler(HttpStatusCode::isError, (req, res) -> { })
                .build();
    }

    JsonNode post(RestClient c, String path, Object body, int expected) {
        var e = c.post().uri(path).contentType(MediaType.APPLICATION_JSON).body(body == null ? Map.of() : body)
                .retrieve().toEntity(String.class);
        assertEquals(expected, e.getStatusCode().value(), e.getBody());
        return KafkaJson.MAPPER.readTree(e.getBody());
    }

    JsonNode get(RestClient c, String path) {
        var e = c.get().uri(path).retrieve().toEntity(String.class);
        assertEquals(200, e.getStatusCode().value(), e.getBody());
        return KafkaJson.MAPPER.readTree(e.getBody());
    }

    TestResultsMessage awaitResults(int protocolId) {
        long end = System.currentTimeMillis() + 30000;
        while (System.currentTimeMillis() < end) {
            for (ConsumerRecord<String, String> r : consumer.poll(Duration.ofMillis(500))) {
                TestResultsMessage m = KafkaJson.read(r.value(), TestResultsMessage.class);
                if (m.protocolId() == protocolId) {
                    return m;
                }
            }
        }
        throw new AssertionError("no tests.results for protocol " + protocolId);
    }

    @Test
    void humidity80GivesNeedsFixWithRemark() {
        RestClient lab = client("lab", "LAB");
        Map<String, Object> body = Map.of(
                "equipmentCode", "TSN-1", "testTypeCode", "INSULATION_RESISTANCE",
                "testDate", LocalDate.now().toString(), "instrumentId", 1,
                "results", List.of(Map.of("parameterCode", "INSULATION_R", "value", 850)),
                "conditions", List.of(Map.of("parameterCode", "INSULATION_TEMP", "value", 18),
                        Map.of("parameterCode", "AIR_HUMIDITY", "value", 80)));
        JsonNode created = post(lab, "/api/tests/protocols", body, 201);
        int id = created.get("id").asInt();
        assertEquals("draft", created.get("status").asString());
        assertEquals("pending", created.get("validationState").asString());
        assertTrue(created.get("number").asString().startsWith("П-"));

        TestResultsMessage m = awaitResults(id);
        assertEquals("TSN-1", m.equipmentId());
        assertEquals("MOhm", m.results().get(0).unit());
        assertTrue(m.conditions().stream().anyMatch(c -> c.parameterCode().equals("AIR_HUMIDITY") && c.value() == 80));

        // processing-service callback
        JsonNode v = post(RestClient.create("http://localhost:" + port), "/internal/protocols/" + id + "/validation",
                Map.of("ok", false, "remarks", List.of(Map.of("parameterCode", "AIR_HUMIDITY",
                        "reasonCode", "TEST_CONDITIONS", "message", "Влажность 80 % выше допустимой 70 %")),
                        "notes", List.of()), 200);
        assertEquals("needs_fix", v.get("status").asString());

        JsonNode d = get(lab, "/api/tests/protocols/" + id);
        assertEquals("needs_fix", d.get("status").asString());
        assertEquals("remarks", d.get("validationState").asString());
        assertEquals("AIR_HUMIDITY", d.get("remarks").get(0).get("parameterCode").asString());
        assertEquals("invalid", d.get("results").get(0).get("validity").asString());
        assertEquals("TEST_CONDITIONS", d.get("results").get(0).get("reasonCode").asString());

        // remarks survive a restart (reconstructed from invalid results and conditions)
        protocolService.clearValidationCache();
        JsonNode d2 = get(lab, "/api/tests/protocols/" + id);
        assertEquals("AIR_HUMIDITY", d2.get("remarks").get(0).get("parameterCode").asString());

        post(lab, "/api/tests/protocols/" + id + "/approve", null, 409);

        // new revision with correct humidity
        Map<String, Object> fixed = Map.of("testDate", LocalDate.now().toString(), "instrumentId", 1,
                "results", List.of(Map.of("parameterCode", "INSULATION_R", "value", 850)),
                "conditions", List.of(Map.of("parameterCode", "INSULATION_TEMP", "value", 18),
                        Map.of("parameterCode", "AIR_HUMIDITY", "value", 55)));
        JsonNode rev = post(lab, "/api/tests/protocols/" + id + "/revise", fixed, 201);
        assertEquals(2, rev.get("revision").asInt());
        assertEquals(id, rev.get("previousId").asInt());
        assertEquals(created.get("number").asString(), rev.get("number").asString());
        assertEquals(2, rev.get("revisions").size());
        assertEquals("needs_fix", get(lab, "/api/tests/protocols/" + id).get("status").asString());
        awaitResults(rev.get("id").asInt());

        byte[] pdf = lab.get().uri("/api/tests/protocols/" + id + "/pdf").retrieve().body(byte[].class);
        assertEquals("%PDF", new String(pdf, 0, 4));
    }

    @Test
    void approvalUpdatesNextDate() {
        RestClient lab = client("lab", "LAB");
        Integer ettId = jdbc.queryForObject("""
                SELECT ett.id FROM equipment_test_type ett JOIN equipment e ON e.id = ett.equipment_id
                JOIN test_type tt ON tt.id = ett.test_type_id WHERE e.code = 'TSN-2' AND tt.code = 'INSULATION_RESISTANCE'""",
                Integer.class);
        LocalDate testDate = LocalDate.now().minusDays(1);
        Map<String, Object> body = Map.of("equipmentTestTypeId", ettId, "testDate", testDate.toString(),
                "instrumentId", 1,
                "results", List.of(Map.of("parameterCode", "INSULATION_R", "value", 900)),
                "conditions", List.of(Map.of("parameterCode", "INSULATION_TEMP", "value", 20),
                        Map.of("parameterCode", "AIR_HUMIDITY", "value", 50)));
        int id = post(lab, "/api/tests/protocols", body, 201).get("id").asInt();

        JsonNode early = post(lab, "/api/tests/protocols/" + id + "/approve", null, 409);
        assertEquals("проверка ещё не завершена", early.get("message").asString());

        post(RestClient.create("http://localhost:" + port), "/internal/protocols/" + id + "/validation",
                Map.of("ok", true, "remarks", List.of(), "notes", List.of()), 200);
        // ENGINEER may read but not approve
        post(client("engineer", "ENGINEER"), "/api/tests/protocols/" + id + "/approve", null, 403);

        JsonNode approved = post(lab, "/api/tests/protocols/" + id + "/approve", null, 200);
        assertEquals("approved", approved.get("status").asString());
        assertFalse(approved.get("approvedBy").isNull());
        assertTrue(approved.get("approvedBy").get("fullName").asString().startsWith("Иванова"));

        Map<String, Object> row = jdbc.queryForMap("SELECT last_date, next_date, status FROM equipment_test_type WHERE id = ?", ettId);
        assertEquals(testDate, ((java.sql.Date) row.get("last_date")).toLocalDate());
        assertEquals(testDate.plusMonths(12), ((java.sql.Date) row.get("next_date")).toLocalDate());
        assertEquals("planned", row.get("status"));

        // protocol history of one unit
        JsonNode tsn2 = get(client("engineer", "ENGINEER"), "/api/tests/protocols?equipmentCode=TSN-2");
        List<Integer> tsn2Ids = new ArrayList<>();
        tsn2.forEach(n -> {
            assertEquals("TSN-2", n.get("equipmentCode").asString());
            tsn2Ids.add(n.get("id").asInt());
        });
        assertTrue(tsn2Ids.contains(id));
        get(lab, "/api/tests/protocols?equipmentCode=TSN-1")
                .forEach(n -> assertEquals("TSN-1", n.get("equipmentCode").asString()));

        JsonNode schedule = get(lab, "/api/tests/schedule?equipmentCode=TSN-2");
        List<String> statuses = new ArrayList<>();
        schedule.forEach(n -> statuses.add(n.get("status").asString()));
        assertTrue(statuses.contains("planned"));

        // report-service moves the next date (work order extra_test)
        JsonNode moved = post(RestClient.create("http://localhost:" + port), "/internal/schedule/" + ettId + "/next-date",
                Map.of("nextDate", LocalDate.now().plusDays(5).toString(), "workOrderId", 1), 200);
        assertEquals("due", moved.get("status").asString());
        assertEquals(5, moved.get("daysLeft").asInt());
    }

    @Test
    void referenceDataAndAuth() {
        RestClient lab = client("lab", "LAB");
        JsonNode types = get(lab, "/api/tests/test-types");
        assertEquals(3, types.size());
        JsonNode ins = types.get(0);
        assertEquals("INSULATION_RESISTANCE", ins.get("code").asString());
        assertEquals(70.0, ins.get("conditions").get(1).get("max").asDouble());
        assertEquals(4, get(lab, "/api/tests/instruments").size());
        assertEquals(2, get(lab, "/api/tests/equipment").size());
        var unauth = RestClient.builder().baseUrl("http://localhost:" + port)
                .defaultStatusHandler(HttpStatusCode::isError, (req, res) -> { }).build()
                .get().uri("/api/tests/schedule").retrieve().toBodilessEntity();
        assertEquals(401, unauth.getStatusCode().value());
        var op = client("operator", "OPERATOR").get().uri("/api/tests/schedule").retrieve().toBodilessEntity();
        assertEquals(403, op.getStatusCode().value());
    }
}
