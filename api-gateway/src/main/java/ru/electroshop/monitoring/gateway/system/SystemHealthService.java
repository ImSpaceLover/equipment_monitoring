package ru.electroshop.monitoring.gateway.system;

import io.netty.channel.ChannelOption;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.HttpClient;
import ru.electroshop.monitoring.gateway.config.Upstreams;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeoutException;

/** Polls the health endpoints of all upstream services concurrently (timeout per service: 2 s). */
@Service
public class SystemHealthService {
    static final Duration TIMEOUT = Duration.ofSeconds(2);

    /** Upstream to check: code, Russian display name, health URL. */
    public record Target(String service, String title, String url) {
    }

    private final List<Target> targets;
    private final WebClient client;
    private final Duration timeout;

    @Autowired
    public SystemHealthService(Upstreams up) {
        this(List.of(
                new Target("auth-service", "Аутентификация и администрирование", health(up.auth())),
                new Target("collector-service", "Сбор данных АСУ ТП", health(up.collector())),
                new Target("test-service", "Испытания и протоколы", health(up.test())),
                new Target("processing-service", "Обработка и достоверность данных", health(up.processing())),
                new Target("diagnostics-service", "Диагностика (IEC 60076-7)", health(up.diagnostics())),
                new Target("report-service", "Отчёты и наряды", health(up.report())),
                new Target("ml-twin", "ML-двойник", join(up.ml(), "/health")),
                new Target("asutp-emulator", "Эмулятор АСУ ТП", join(up.emulator(), "/health"))), TIMEOUT);
    }

    SystemHealthService(List<Target> targets, Duration timeout) {
        this.targets = targets;
        HttpClient http = HttpClient.create()
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, (int) timeout.toMillis())
                .responseTimeout(timeout);
        this.client = WebClient.builder().clientConnector(new ReactorClientHttpConnector(http)).build();
        this.timeout = timeout;
    }

    /** All targets in a fixed order; never fails (an unreachable service is DOWN). */
    public Mono<List<ServiceStatus>> check() {
        return Flux.fromIterable(targets).flatMapSequential(this::check).collectList();
    }

    Mono<ServiceStatus> check(Target t) {
        return Mono.defer(() -> {
            long start = System.nanoTime();
            return client.get().uri(t.url()).retrieve().toBodilessEntity()
                    .timeout(timeout)
                    .map(r -> new ServiceStatus(t.service(), t.title(), ServiceStatus.UP, ms(start), t.url(), null))
                    .onErrorResume(e -> Mono.just(new ServiceStatus(t.service(), t.title(), ServiceStatus.DOWN,
                            ms(start), t.url(), reason(e))));
        });
    }

    private static long ms(long startNanos) {
        return Duration.ofNanos(System.nanoTime() - startNanos).toMillis();
    }

    String reason(Throwable e) {
        if (e instanceof WebClientResponseException w) {
            return "HTTP " + w.getStatusCode().value();
        }
        Throwable root = e;
        for (Throwable t = e; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof TimeoutException || t.getClass().getSimpleName().contains("Timeout")) {
                return "нет ответа за " + timeout.toMillis() + " мс";
            }
            root = t;
        }
        String m = root.getMessage();
        return root.getClass().getSimpleName() + (m == null ? "" : ": " + m);
    }

    private static String health(String base) {
        return join(base, "/actuator/health");
    }

    private static String join(String base, String path) {
        return base.endsWith("/") ? base.substring(0, base.length() - 1) + path : base + path;
    }
}
