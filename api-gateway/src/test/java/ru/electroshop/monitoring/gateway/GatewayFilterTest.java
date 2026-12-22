package ru.electroshop.monitoring.gateway;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;
import ru.electroshop.monitoring.common.security.JwtService;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

/** Role matrix of the JWT filter against a stub backend that echoes what it received. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class GatewayFilterTest {
    static final String SECRET = "gateway-test-jwt-signing-key-0123456789abcdef";
    static final HttpServer STUB = startStub();

    @LocalServerPort
    int port;

    @Autowired
    JwtService jwtService;

    WebTestClient client;

    static HttpServer startStub() {
        try {
            HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            s.createContext("/", ex -> {
                String q = ex.getRequestURI().getRawQuery();
                String body = "path=" + ex.getRequestURI().getPath() + (q == null ? "" : "?" + q)
                        + "\nlogin=" + ex.getRequestHeaders().getFirst("X-User-Login")
                        + "\nrole=" + ex.getRequestHeaders().getFirst("X-User-Role")
                        + "\nauth=" + ex.getRequestHeaders().getFirst("Authorization") + "\n";
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().add("Content-Type", "text/plain");
                ex.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = ex.getResponseBody()) {
                    os.write(bytes);
                }
            });
            s.start();
            return s;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @AfterAll
    static void stop() {
        STUB.stop(0);
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        String url = "http://127.0.0.1:" + STUB.getAddress().getPort();
        r.add("JWT_SECRET", () -> SECRET);
        for (String k : new String[]{"AUTH_URL", "COLLECTOR_URL", "TEST_URL", "PROCESSING_URL", "DIAGNOSTICS_URL",
                "ML_URL", "REPORT_URL", "EMULATOR_URL"}) {
            r.add(k, () -> url);
        }
    }

    @BeforeEach
    void setUp() {
        client = WebTestClient.bindToServer().baseUrl("http://localhost:" + port).build();
    }

    private String token(String role) {
        return jwtService.issue(role.toLowerCase(), role, 1);
    }

    private WebTestClient.ResponseSpec get(String path, String role) {
        var spec = client.get().uri(path);
        if (role != null) {
            spec = spec.header(HttpHeaders.AUTHORIZATION, "Bearer " + token(role));
        }
        return spec.exchange();
    }

    @Test
    void missingTokenIs401WithJson() {
        get("/api/diagnostics/equipment", null).expectStatus().isUnauthorized()
                .expectBody().jsonPath("$.error").isEqualTo("UNAUTHORIZED").jsonPath("$.message").exists();
    }

    @Test
    void invalidTokenIs401() {
        client.get().uri("/api/diagnostics/equipment").header(HttpHeaders.AUTHORIZATION, "Bearer abc.def.ghi")
                .exchange().expectStatus().isUnauthorized();
        JwtService other = new JwtService("some-other-signing-key-0123456789abcdefgh", java.time.Duration.ofHours(1));
        client.get().uri("/api/diagnostics/equipment")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + other.issue("x", "ADMIN", 1))
                .exchange().expectStatus().isUnauthorized();
    }

    @Test
    void wrongRoleIs403() {
        get("/api/collector/connections", "LAB").expectStatus().isForbidden()
                .expectBody().jsonPath("$.error").isEqualTo("FORBIDDEN");
        get("/api/tests/schedule", "OPERATOR").expectStatus().isForbidden();
        get("/api/ml/models", "OPERATOR").expectStatus().isForbidden();
        get("/api/reports", "LAB").expectStatus().isForbidden();
        get("/api/auth/users", "ENGINEER").expectStatus().isForbidden();
        get("/api/audit", "ENGINEER").expectStatus().isForbidden();
        get("/api/admin/backups", "OPERATOR").expectStatus().isForbidden();
        get("/api/emulator/scenarios", "LAB").expectStatus().isForbidden();
        get("/api/emulator/scenarios", "ENGINEER").expectStatus().isForbidden();
        get("/api/collector/connections", "DEMO").expectStatus().isForbidden();
        get("/api/reports", "DEMO").expectStatus().isForbidden();
    }

    @Test
    void rightRolePassesThroughWithIdentityHeaders() {
        String body = get("/api/collector/connections?x=1", "OPERATOR").expectStatus().isOk()
                .expectBody(String.class).returnResult().getResponseBody();
        org.assertj.core.api.Assertions.assertThat(body)
                .contains("path=/api/collector/connections?x=1", "login=operator", "role=OPERATOR", "auth=Bearer ");
        get("/api/tests/schedule", "LAB").expectStatus().isOk();
        get("/api/diagnostics/equipment", "LAB").expectStatus().isOk();
        get("/api/diagnostics/warnings", "DEMO").expectStatus().isOk();
        get("/api/emulator/state", "DEMO").expectStatus().isOk();
        get("/api/auth/me", "LAB").expectStatus().isOk();
        get("/api/work-orders", "ENGINEER").expectStatus().isOk();
        get("/api/auth/users", "ADMIN").expectStatus().isOk();
        get("/api/collector/connections", "ADMIN").expectStatus().isOk();
    }

    @Test
    void tokenQueryParameterWorksAndIsKept() {
        String t = token("LAB");
        client.get().uri("/api/diagnostics/equipment?token=" + t).exchange().expectStatus().isOk()
                .expectBody(String.class).value(b -> org.assertj.core.api.Assertions.assertThat(b)
                        .contains("token=" + t, "login=lab"));
        client.get().uri("/api/collector/x?token=" + t).exchange().expectStatus().isForbidden();
        client.get().uri("/api/diagnostics/equipment?token=bad").exchange().expectStatus().isUnauthorized();
    }

    @Test
    void monitorRoutesAreForEngineerAndAdminOnly() {
        get("/api/diagnostics/monitor/snapshot", "ENGINEER").expectStatus().isOk().expectBody(String.class)
                .value(b -> org.assertj.core.api.Assertions.assertThat(b)
                        .contains("path=/api/diagnostics/monitor/snapshot", "role=ENGINEER"));
        get("/api/diagnostics/monitor/TSN-1/context", "ADMIN").expectStatus().isOk();
        client.post().uri("/api/diagnostics/monitor/TSN-1/series")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token("ENGINEER")).exchange().expectStatus().isOk();
        for (String role : new String[]{"OPERATOR", "LAB", "DEMO"}) {
            get("/api/diagnostics/monitor/snapshot", role).expectStatus().isForbidden()
                    .expectBody().jsonPath("$.error").isEqualTo("FORBIDDEN");
            get("/api/diagnostics/monitor/TSN-1/context", role).expectStatus().isForbidden();
            client.post().uri("/api/diagnostics/monitor/TSN-1/series")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token(role)).exchange().expectStatus().isForbidden();
        }
        get("/api/diagnostics/monitor/snapshot", null).expectStatus().isUnauthorized();
        client.post().uri("/api/diagnostics/monitor/TSN-1/series").exchange().expectStatus().isUnauthorized();
        // the original diagnostics routes are unchanged: operator acknowledgement still passes the gateway
        client.post().uri("/api/diagnostics/warnings/1/ack?expectedLevel=2")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token("OPERATOR")).exchange().expectStatus().isOk();
        get("/api/diagnostics/equipment", "DEMO").expectStatus().isOk();
    }

    @Test
    void publicPathsNeedNoToken() {
        client.post().uri("/api/auth/login").exchange().expectStatus().isOk();
        client.post().uri("/api/auth/refresh").exchange().expectStatus().isOk();
        client.get().uri("/actuator/health").exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.status").isEqualTo("UP");
    }

    @Test
    void spoofedIdentityHeadersAreReplaced() {
        client.get().uri("/api/diagnostics/x").header(HttpHeaders.AUTHORIZATION, "Bearer " + token("LAB"))
                .header("X-User-Login", "admin").header("X-User-Role", "ADMIN")
                .exchange().expectStatus().isOk().expectBody(String.class)
                .value(b -> org.assertj.core.api.Assertions.assertThat(b).contains("login=lab", "role=LAB")
                        .doesNotContain("login=admin"));
        client.post().uri("/api/auth/login").header("X-User-Login", "admin").exchange()
                .expectBody(String.class).value(b -> org.assertj.core.api.Assertions.assertThat(b).contains("login=null"));
    }

    @Test
    void prefixesAreRewrittenForMlAndEmulator() {
        get("/api/ml/train", "ENGINEER").expectStatus().isOk().expectBody(String.class)
                .value(b -> org.assertj.core.api.Assertions.assertThat(b).contains("path=/ml/train\n"));
        get("/api/emulator/scenarios/comm_loss", "DEMO").expectStatus().isOk().expectBody(String.class)
                .value(b -> org.assertj.core.api.Assertions.assertThat(b).contains("path=/scenarios/comm_loss\n"));
        get("/api/reports/5", "ENGINEER").expectStatus().isOk().expectBody(String.class)
                .value(b -> org.assertj.core.api.Assertions.assertThat(b).contains("path=/api/reports/5\n"));
    }

    @Test
    void systemOverviewIsAnsweredByTheGatewayForAdminOnly() {
        // the stub answers 200 on every path, so all 8 upstreams are UP; the body is JSON, not the stub echo
        get("/api/admin/system", "ADMIN").expectStatus().isOk()
                .expectBody()
                .jsonPath("$.length()").isEqualTo(8)
                .jsonPath("$[0].service").isEqualTo("auth-service")
                .jsonPath("$[0].title").isEqualTo("Аутентификация и администрирование")
                .jsonPath("$[0].status").isEqualTo("UP")
                .jsonPath("$[0].url").value(u -> org.assertj.core.api.Assertions.assertThat((String) u)
                        .endsWith("/actuator/health"))
                .jsonPath("$[0].responseMs").exists()
                .jsonPath("$[6].service").isEqualTo("ml-twin")
                .jsonPath("$[6].url").value(u -> org.assertj.core.api.Assertions.assertThat((String) u)
                        .endsWith("/health"))
                .jsonPath("$[7].service").isEqualTo("asutp-emulator")
                .jsonPath("$[?(@.status != 'UP')]").isEmpty();
        get("/api/admin/system", "ENGINEER").expectStatus().isForbidden();
        get("/api/admin/system", "DEMO").expectStatus().isForbidden();
        get("/api/admin/system", null).expectStatus().isUnauthorized();
        // other /api/admin paths still go to auth-service
        get("/api/admin/backups", "ADMIN").expectStatus().isOk().expectBody(String.class)
                .value(b -> org.assertj.core.api.Assertions.assertThat(b).contains("path=/api/admin/backups"));
    }

    @Test
    void corsPreflightIsAnsweredWithoutToken() {
        client.method(HttpMethod.OPTIONS).uri("/api/diagnostics/equipment")
                .header(HttpHeaders.ORIGIN, "http://localhost:3000")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "authorization")
                .exchange().expectStatus().isOk()
                .expectHeader().valueEquals(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "http://localhost:3000");
        get("/api/diagnostics/equipment", null).expectStatus().isUnauthorized();
    }
}
