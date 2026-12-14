package ru.electroshop.monitoring.gateway.config;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;

import java.net.ConnectException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class UpstreamUnavailableHandlerTest {

    private final UpstreamUnavailableHandler handler = new UpstreamUnavailableHandler();

    @Test
    void connectionRefusedBecomes503() {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/reports"));
        Throwable ex = new RuntimeException("wrapped", new ConnectException("Connection refused"));

        handler.handle(exchange, ex).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(exchange.getResponse().getBodyAsString().block())
                .contains("SERVICE_UNAVAILABLE").contains("/api/reports");
    }

    @Test
    void otherErrorsArePassedOn() {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/reports"));
        IllegalStateException ex = new IllegalStateException("boom");

        assertThatThrownBy(() -> handler.handle(exchange, ex).block()).isSameAs(ex);
    }
}
