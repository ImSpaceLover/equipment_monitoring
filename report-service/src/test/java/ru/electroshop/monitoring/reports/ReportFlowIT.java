package ru.electroshop.monitoring.reports;

import com.sun.net.httpserver.HttpServer;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.flywaydb.core.Flyway;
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
import ru.electroshop.monitoring.common.security.JwtService;
import tools.jackson.databind.JsonNode;

import java.io.ByteArrayInputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Report over seeded model-time data, PDF/DOCX, approval, work orders (extra_test calls a stub test-service). */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "jwt.secret=integration-test-secret-0123456789abcdef",
        "reports.storage-dir=target/it-reports"
})
class ReportFlowIT {
    static final PostgreSQLContainer DB = new PostgreSQLContainer(
            DockerImageName.parse("timescale/timescaledb:latest-pg16").asCompatibleSubstituteFor("postgres"))
            .withDatabaseName("monitoring").withUsername("monitoring").withPassword("monitoring");
    static final KafkaContainer KAFKA = new KafkaContainer(DockerImageName.parse("apache/kafka:4.1.1"));
    static final List<String> STUB_CALLS = new CopyOnWriteArrayList<>();
    static final HttpServer STUB;

    static {
        DB.start();
        KAFKA.start();
        try (Connection c = DriverManager.getConnection(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword());
             Statement s = c.createStatement()) {
            s.execute("DROP EXTENSION IF EXISTS timescaledb");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        Flyway.configure().dataSource(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword())
                .locations("filesystem:../db/migration", "filesystem:../db/callbacks")
                .schemas("public").load().migrate();
        try {
            STUB = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            STUB.createContext("/internal/schedule/", ex -> {
                String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                STUB_CALLS.add(ex.getRequestURI().getPath() + " " + body);
                byte[] resp = "{}".getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().add("Content-Type", "application/json");
                ex.sendResponseHeaders(200, resp.length);
                ex.getResponseBody().write(resp);
                ex.close();
            });
            STUB.start();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        String url = DB.getJdbcUrl();
        r.add("spring.datasource.url", () -> url + (url.contains("?") ? "&" : "?") + "currentSchema=monitoring");
        r.add("spring.datasource.username", DB::getUsername);
        r.add("spring.datasource.password", DB::getPassword);
        r.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        r.add("reports.test-service-url", () -> "http://127.0.0.1:" + STUB.getAddress().getPort());
    }

    @LocalServerPort
    int port;
    @Autowired
    JwtService jwt;
    @Autowired
    JdbcTemplate jdbc;

    RestClient client(String login, String role) {
        Integer uid = jdbc.queryForObject("SELECT id FROM app_user WHERE login = ?", Integer.class, login);
        return RestClient.builder().baseUrl("http://localhost:" + port)
                .defaultHeader("Authorization", "Bearer " + jwt.issue(login, role, uid))
                .defaultStatusHandler(HttpStatusCode::isError, (req, res) -> { })
                .build();
    }

    JsonNode send(RestClient c, String method, String path, Object body, int expected) {
        var spec = c.method(org.springframework.http.HttpMethod.valueOf(method)).uri(path);
        if (body != null) {
            spec = spec.contentType(MediaType.APPLICATION_JSON).body(body);
        }
        var e = spec.retrieve().toEntity(String.class);
        assertEquals(expected, e.getStatusCode().value(), e.getBody());
        return e.getBody() == null ? null : KafkaJson.MAPPER.readTree(e.getBody());
    }

    void seedModelData() {
        String ep = """
                (SELECT ep.id FROM equipment_parameter ep JOIN equipment e ON e.id = ep.equipment_id
                 JOIN parameter p ON p.id = ep.parameter_id WHERE e.code = 'TSN-1' AND p.code = '%s')""";
        String m = "(SELECT id FROM method WHERE code = 'IEC60076_7_DIFF')";
        String[][] rows = {
                {"THETA_H", "2026-07-10T10:00:00Z", "95"}, {"THETA_H", "2026-07-10T14:00:00Z", "117.5"},
                {"THETA_H", "2026-07-09T14:00:00Z", "130"},
                {"L", "2026-07-10T00:00:00Z", "4320000"}, {"L", "2026-07-10T23:59:00Z", "4320042.5"},
                {"REMAINING_LIFE", "2026-07-10T23:59:00Z", "107999.3"},
                {"REMAINING_LIFE_PCT", "2026-07-10T23:59:00Z", "59.99"}};
        for (String[] r : rows) {
            jdbc.update("INSERT INTO calc_value (equipment_parameter_id, method_id, ts, value) VALUES ("
                    + ep.formatted(r[0]) + ", " + m + ", ?::timestamptz, ?::numeric)", r[1], r[2]);
        }
        jdbc.update("""
                INSERT INTO warning (equipment_id, source, rule_id, level, value, raised_at, status)
                SELECT e.id, 'rule', r.id, 3, 117.5, '2026-07-10T14:00:00Z', 'active'
                FROM equipment e, rule r JOIN parameter p ON p.id = r.parameter_id
                WHERE e.code = 'TSN-1' AND p.code = 'THETA_H' AND r.level = 3""");
        jdbc.update("""
                INSERT INTO ml_model (equipment_id, method_id, version, fit_threshold, is_active)
                SELECT e.id, m.id, 'it-1', 2.0, true FROM equipment e, method m WHERE e.code = 'TSN-1' AND m.code = 'ML_TOPOIL'""");
        jdbc.update("""
                INSERT INTO warning (equipment_id, source, ml_model_id, level, value, raised_at, status)
                SELECT e.id, 'ml', mm.id, 1, 1, '2026-07-10T16:00:00Z', 'active'
                FROM equipment e JOIN ml_model mm ON mm.equipment_id = e.id WHERE e.code = 'TSN-1'""");
        jdbc.update("""
                INSERT INTO event (equipment_id, event_type_id, ts, value)
                SELECT e.id, t.id, '2026-07-10T15:00:00Z', 19245 FROM equipment e, event_type t
                WHERE e.code = 'TSN-1' AND t.code = 'SHORT_CIRCUIT'""");
    }

    @Test
    void reportLifecycle() throws Exception {
        seedModelData();
        RestClient eng = client("engineer", "ENGINEER");
        send(client("lab", "LAB"), "POST", "/api/reports", Map.of("lastModelDay", true), 403);

        JsonNode r = send(eng, "POST", "/api/reports", Map.of("lastModelDay", true, "equipment", List.of()), 201);
        int id = r.get("id").asInt();
        assertEquals("draft", r.get("status").asString());
        assertEquals("2026-07-10", r.get("modelPeriodFrom").asString());
        assertEquals(LocalDate.now().toString(), r.get("periodFrom").asString());
        JsonNode s1 = r.get("summary").get(0);
        assertEquals("TSN-1", s1.get("equipmentCode").asString());
        assertEquals(117.5, s1.get("maxThetaH").asDouble(), 1e-9);
        assertEquals(42.5, s1.get("wearMin").asDouble(), 1e-9);
        assertEquals(59.99, s1.get("remainingLifePct").asDouble(), 1e-9);
        assertEquals(2, r.get("warnings").size());
        assertEquals(1, r.get("events").size());
        List<String> kinds = new java.util.ArrayList<>();
        r.get("recommendations").forEach(x -> kinds.add(x.get("equipmentCode").asString() + ":" + x.get("kind").asString()));
        assertTrue(kinds.contains("TSN-1:EXTRA_TEST"), kinds.toString());
        assertTrue(kinds.contains("TSN-1:COOLING_CHECK"), kinds.toString());
        assertTrue(kinds.contains("TSN-2:OVERDUE_TESTS"), kinds.toString());

        // explicit period: same dates for both time bases
        JsonNode r2 = send(eng, "POST", "/api/reports", Map.of("periodFrom", "2026-07-09", "periodTo", "2026-07-09",
                "equipment", List.of("TSN-1")), 201);
        assertEquals(130.0, r2.get("summary").get(0).get("maxThetaH").asDouble(), 1e-9);
        assertEquals(1, r2.get("summary").size());
        send(eng, "POST", "/api/reports", Map.of("periodFrom", "2026-07-09", "equipment", List.of("XX")), 400);

        assertEquals(2, send(eng, "GET", "/api/reports", null, 200).size());

        byte[] pdf = eng.get().uri("/api/reports/" + id + "/pdf").retrieve().body(byte[].class);
        assertEquals("%PDF", new String(pdf, 0, 4, StandardCharsets.ISO_8859_1));
        byte[] docx = eng.get().uri("/api/reports/" + id + "/docx").retrieve().body(byte[].class);
        try (XWPFDocument d = new XWPFDocument(new ByteArrayInputStream(docx))) {
            assertTrue(d.getTables().size() >= 5);
        }

        // work orders
        JsonNode wo = send(eng, "POST", "/api/reports/" + id + "/work-orders", Map.of("equipmentCode", "TSN-1",
                "kind", "maintenance", "text", "Проверить вентиляторы дутья", "dueDate", "2026-12-20"), 201);
        assertEquals("issued", wo.get("status").asString());
        Integer ettId = jdbc.queryForObject("""
                SELECT ett.id FROM equipment_test_type ett JOIN equipment e ON e.id = ett.equipment_id
                JOIN test_type tt ON tt.id = ett.test_type_id WHERE e.code = 'TSN-1' AND tt.code = 'TG_DELTA'""",
                Integer.class);
        JsonNode extra = send(eng, "POST", "/api/reports/" + id + "/work-orders", Map.of("equipmentCode", "TSN-1",
                "kind", "extra_test", "testTypeCode", "TG_DELTA", "text", "Внеочередное измерение tg δ",
                "dueDate", "2026-12-18"), 201);
        assertEquals(ettId.intValue(), extra.get("equipmentTestTypeId").asInt());
        assertEquals(1, STUB_CALLS.size());
        assertTrue(STUB_CALLS.get(0).startsWith("/internal/schedule/" + ettId + "/next-date"), STUB_CALLS.get(0));
        assertTrue(STUB_CALLS.get(0).contains("\"nextDate\":\"2026-12-18\""), STUB_CALLS.get(0));
        assertTrue(STUB_CALLS.get(0).contains("\"workOrderId\":" + extra.get("id").asInt()), STUB_CALLS.get(0));
        send(eng, "POST", "/api/reports/" + id + "/work-orders", Map.of("equipmentCode", "TSN-1",
                "kind", "extra_test", "text", "x"), 400);

        JsonNode patched = send(eng, "PATCH", "/api/work-orders/" + wo.get("id").asInt(), Map.of("status", "done"), 200);
        assertEquals("done", patched.get("status").asString());
        send(eng, "PUT", "/api/work-orders/" + wo.get("id").asInt(), Map.of("status", "bogus"), 400);
        assertEquals(1, send(eng, "GET", "/api/work-orders?status=done&equipmentCode=TSN-1", null, 200).size());
        assertEquals(2, send(eng, "GET", "/api/work-orders", null, 200).size());
        assertEquals(2, send(eng, "GET", "/api/work-orders?equipmentCode=TSN-1", null, 200).size());
        assertEquals(0, send(eng, "GET", "/api/work-orders?equipmentCode=TSN-2", null, 200).size());

        JsonNode approved = send(eng, "POST", "/api/reports/" + id + "/approve", null, 200);
        assertEquals("approved", approved.get("status").asString());
        assertTrue(approved.get("approvedBy").get("fullName").asString().startsWith("Сидоров"));
        assertEquals(2, approved.get("workOrders").size());
        send(eng, "POST", "/api/reports/" + id + "/approve", null, 409);

        // snapshot lost -> recomputed from the stored period
        jdbc.update("UPDATE report SET file_path = NULL WHERE id = ?", id);
        assertEquals("approved", send(eng, "GET", "/api/reports/" + id, null, 200).get("status").asString());
    }
}
