package ru.electroshop.monitoring.gateway.system;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;

/** UP / DOWN (HTTP 503, refused connection, timeout) against a stub HTTP server; checks run concurrently. */
class SystemHealthServiceTest {
    static HttpServer stub;
    static String base;

    @BeforeAll
    static void start() throws IOException {
        stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        stub.setExecutor(Executors.newFixedThreadPool(8));
        stub.createContext("/up", ex -> reply(ex, 200, "{\"status\":\"UP\"}"));
        stub.createContext("/down", ex -> reply(ex, 503, "{\"status\":\"DOWN\"}"));
        stub.createContext("/slow", ex -> {
            try {
                Thread.sleep(1500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            reply(ex, 200, "{\"status\":\"UP\"}");
        });
        stub.start();
        base = "http://127.0.0.1:" + stub.getAddress().getPort();
    }

    static void reply(com.sun.net.httpserver.HttpExchange ex, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    @AfterAll
    static void stop() {
        stub.stop(0);
    }

    static int closedPort() throws IOException {
        try (ServerSocket s = new ServerSocket(0)) {
            return s.getLocalPort();
        }
    }

    @Test
    void reportsUpAndDownInTargetOrder() throws IOException {
        SystemHealthService service = new SystemHealthService(List.of(
                new SystemHealthService.Target("a", "Сервис A", base + "/up"),
                new SystemHealthService.Target("b", "Сервис B", base + "/down"),
                new SystemHealthService.Target("c", "Сервис C", "http://127.0.0.1:" + closedPort() + "/health"),
                new SystemHealthService.Target("d", "Сервис D", base + "/slow"),
                new SystemHealthService.Target("e", "Сервис E", base + "/slow")), Duration.ofMillis(500));
        long start = System.nanoTime();
        List<ServiceStatus> r = service.check().block(Duration.ofSeconds(10));
        long elapsedMs = Duration.ofNanos(System.nanoTime() - start).toMillis();

        assertThat(r).extracting(ServiceStatus::service).containsExactly("a", "b", "c", "d", "e");
        assertThat(r).extracting(ServiceStatus::status).containsExactly("UP", "DOWN", "DOWN", "DOWN", "DOWN");
        assertThat(r.get(0).title()).isEqualTo("Сервис A");
        assertThat(r.get(0).url()).isEqualTo(base + "/up");
        assertThat(r.get(0).error()).isNull();
        assertThat(r.get(1).error()).isEqualTo("HTTP 503");
        assertThat(r.get(2).error()).isNotBlank();
        assertThat(r.get(3).error()).contains("500 мс");
        assertThat(r.get(3).responseMs()).isBetween(400L, 1400L);
        // the two slow services are checked concurrently: well below 2 x 1.5 s
        assertThat(elapsedMs).isLessThan(1400L);
    }
}
