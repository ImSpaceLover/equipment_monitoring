package ru.electroshop.monitoring.auth;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestClient;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import ru.electroshop.monitoring.common.security.JwtService;
import ru.electroshop.monitoring.common.security.MonitoringPrincipal;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * TimescaleDB + Kafka in Testcontainers, schema migrated with the project's Flyway scripts.
 * Checks login of the 5 demo users (4 of V3 and demo of V4), audit storage through topic "audit", role checks and backup requests.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AuthServiceIT {
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
            DockerImageName.parse("timescale/timescaledb:latest-pg16").asCompatibleSubstituteFor("postgres"))
            .withDatabaseName("monitoring").withUsername("monitoring").withPassword("monitoring");
    static final KafkaContainer KAFKA = new KafkaContainer(DockerImageName.parse("apache/kafka:4.1.1"));
    static final Path BACKUP_DIR;

    static {
        POSTGRES.start();
        KAFKA.start();
        migrate();
        try {
            BACKUP_DIR = Files.createTempDirectory("auth-it-backups");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Same as compose: db/init drops the pre-installed extension, Flyway (with db/callbacks) migrates. */
    static void migrate() {
        try (Connection c = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(),
                POSTGRES.getPassword()); Statement s = c.createStatement()) {
            s.execute("DROP EXTENSION IF EXISTS timescaledb");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("filesystem:../db/migration", "filesystem:../db/callbacks")
                .schemas("public")
                .load()
                .migrate();
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("DB_HOST", POSTGRES::getHost);
        r.add("DB_PORT", () -> POSTGRES.getMappedPort(5432));
        r.add("DB_NAME", () -> "monitoring");
        r.add("KAFKA_BOOTSTRAP_SERVERS", KAFKA::getBootstrapServers);
        r.add("JWT_SECRET", () -> "integration-test-jwt-signing-key-0123456789");
        r.add("BACKUP_DIR", BACKUP_DIR::toString);
    }

    @LocalServerPort
    int port;

    @Autowired
    JwtService jwtService;

    @Autowired
    JdbcTemplate jdbc;

    private RestClient client() {
        return RestClient.builder().baseUrl("http://localhost:" + port)
                .defaultStatusHandler(HttpStatusCode::isError, (req, res) -> {
                })
                .build();
    }

    @SuppressWarnings("unchecked")
    private ResponseEntity<Map<String, Object>> login(String login, String password) {
        return (ResponseEntity<Map<String, Object>>) (ResponseEntity<?>) client().post().uri("/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("login", login, "password", password))
                .retrieve().toEntity(Map.class);
    }

    private String token(String user) {
        return (String) login(user, user).getBody().get("token");
    }

    @Test
    @SuppressWarnings("unchecked")
    void demoUsersLogInAndAuditIsStored() throws Exception {
        Map<String, String> roles = Map.of("lab", "LAB", "operator", "OPERATOR", "engineer", "ENGINEER", "admin", "ADMIN",
                "demo", "DEMO");
        for (var e : roles.entrySet()) {
            ResponseEntity<Map<String, Object>> r = login(e.getKey(), e.getKey());
            assertThat(r.getStatusCode().value()).as(e.getKey()).isEqualTo(200);
            assertThat(r.getBody()).containsEntry("tokenType", "Bearer").containsKey("expiresAt");
            Map<String, Object> user = (Map<String, Object>) r.getBody().get("user");
            assertThat(user).containsEntry("login", e.getKey()).containsEntry("role", e.getValue())
                    .doesNotContainKey("passwordHash");
            MonitoringPrincipal p = jwtService.parse((String) r.getBody().get("token"));
            assertThat(p.login()).isEqualTo(e.getKey());
            assertThat(p.role()).isEqualTo(e.getValue());
        }
        assertThat(login("admin", "wrong").getStatusCode().value()).isEqualTo(401);
        assertThat(login("ghost", "ghost").getStatusCode().value()).isEqualTo(401);

        // audit events go through Kafka topic "audit" and are stored by the listener
        long deadline = System.currentTimeMillis() + 60_000;
        Integer logins = 0;
        Integer failed = 0;
        while (System.currentTimeMillis() < deadline) {
            logins = jdbc.queryForObject("SELECT count(DISTINCT user_id) FROM monitoring.audit_log "
                    + "WHERE action = 'LOGIN' AND user_id IS NOT NULL", Integer.class);
            failed = jdbc.queryForObject("SELECT count(*) FROM monitoring.audit_log WHERE action = 'LOGIN_FAILED'",
                    Integer.class);
            if (logins >= 5 && failed >= 2) {
                break;
            }
            Thread.sleep(500);
        }
        assertThat(logins).isGreaterThanOrEqualTo(5);
        assertThat(failed).isGreaterThanOrEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT details->>'reason' FROM monitoring.audit_log "
                + "WHERE action = 'LOGIN_FAILED' AND user_id IS NULL LIMIT 1", String.class)).isEqualTo("unknown login");

        String admin = token("admin");
        Map<String, Object> page = client().get().uri("/api/audit?action=LOGIN&user=engineer")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin).retrieve().body(Map.class);
        List<Map<String, Object>> content = (List<Map<String, Object>>) page.get("content");
        assertThat(content).isNotEmpty();
        assertThat(content.get(0)).containsEntry("userLogin", "engineer").containsEntry("action", "LOGIN");
        assertThat(content.get(0).get("userFullName")).asString().contains("Сидоров");
    }

    @Test
    void adminCanInspectMonitoringDataOnly() {
        String admin = "Bearer " + token("admin");
        String tables = "/api/admin/sql/tables";
        String query = "/api/admin/sql/query";
        assertThat(client().get().uri(tables).retrieve().toBodilessEntity().getStatusCode().value()).isEqualTo(401);
        for (String user : List.of("lab", "engineer", "operator", "demo")) {
            String bearer = "Bearer " + token(user);
            assertThat(client().get().uri(tables).header(HttpHeaders.AUTHORIZATION, bearer)
                    .retrieve().toBodilessEntity().getStatusCode().value()).isEqualTo(403);
            assertThat(client().post().uri(query).header(HttpHeaders.AUTHORIZATION, bearer)
                    .body(Map.of("sql", "SELECT * FROM equipment"))
                    .retrieve().toBodilessEntity().getStatusCode().value()).isEqualTo(403);
        }
        assertThat(client().get().uri(tables).header(HttpHeaders.AUTHORIZATION, admin).retrieve().body(String.class))
                .contains("measurement", "warning", "equipment").doesNotContain("app_user", "password_hash");
        assertThat(client().post().uri(query).header(HttpHeaders.AUTHORIZATION, admin)
                .body(Map.of("sql", "SELECT code FROM monitoring.equipment ORDER BY code LIMIT 1"))
                .retrieve().body(String.class)).contains("TSN-1", "\"truncated\":true").doesNotContain("TSN-2");
        assertThat(client().post().uri(query).header(HttpHeaders.AUTHORIZATION, admin)
                .body(Map.of("sql", "SELECT code FROM equipment WHERE code = 'TSN-2'"))
                .retrieve().body(String.class)).contains("TSN-2").doesNotContain("TSN-1");
        assertThat(client().post().uri(query).header(HttpHeaders.AUTHORIZATION, admin)
                .body(Map.of("sql", "SELECT * FROM app_user"))
                .retrieve().toBodilessEntity().getStatusCode().value()).isEqualTo(400);
    }

    @Test
    void rolesAreEnforcedAndMeWorks() {
        String lab = token("lab");
        String admin = token("admin");
        assertThat(client().get().uri("/api/auth/users").retrieve().toBodilessEntity().getStatusCode().value())
                .isEqualTo(401);
        assertThat(client().get().uri("/api/auth/users").header(HttpHeaders.AUTHORIZATION, "Bearer " + lab)
                .retrieve().toBodilessEntity().getStatusCode().value()).isEqualTo(403);
        assertThat(client().get().uri("/api/auth/users").header(HttpHeaders.AUTHORIZATION, "Bearer " + admin)
                .retrieve().body(String.class)).contains("\"login\":\"engineer\"").doesNotContain("$2a$");
        assertThat(client().get().uri("/api/auth/roles").header(HttpHeaders.AUTHORIZATION, "Bearer " + admin)
                .retrieve().body(String.class)).contains("\"code\":\"DEMO\"").contains("Демонстрация сценариев");
        assertThat(client().get().uri("/api/auth/users").header(HttpHeaders.AUTHORIZATION, "Bearer " + token("demo"))
                .retrieve().toBodilessEntity().getStatusCode().value()).isEqualTo(403);
        assertThat(client().get().uri("/api/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + lab)
                .retrieve().body(String.class)).contains("\"login\":\"lab\"");
        assertThat(client().post().uri("/api/auth/refresh").header(HttpHeaders.AUTHORIZATION, "Bearer " + lab)
                .retrieve().toBodilessEntity().getStatusCode().value()).isEqualTo(200);
    }

    @Test
    @SuppressWarnings("unchecked")
    void userLifecycleAndBackupRequest() {
        String admin = token("admin");
        Map<String, Object> created = client().post().uri("/api/auth/users")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin).contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("login", "it-user", "fullName", "IT User", "roleCode", "OPERATOR", "password", "pw123"))
                .retrieve().body(Map.class);
        int id = ((Number) created.get("id")).intValue();
        assertThat(login("it-user", "pw123").getStatusCode().value()).isEqualTo(200);
        client().put().uri("/api/auth/users/" + id).header(HttpHeaders.AUTHORIZATION, "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON).body(Map.of("isActive", false)).retrieve().toBodilessEntity();
        assertThat(login("it-user", "pw123").getStatusCode().value()).isEqualTo(401);

        Map<String, Object> backup = client().post().uri("/api/admin/backup")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin).retrieve().body(Map.class);
        assertThat(backup).containsEntry("status", "requested");
        assertThat(BACKUP_DIR.resolve("requests").resolve(backup.get("name") + ".req")).exists();
    }
}
