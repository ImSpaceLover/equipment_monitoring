package ru.electroshop.monitoring.gateway.config;

import io.jsonwebtoken.JwtException;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;
import ru.electroshop.monitoring.common.security.JwtService;
import ru.electroshop.monitoring.common.security.MonitoringPrincipal;

import java.nio.charset.StandardCharsets;

/**
 * Validates the JWT ("Authorization: Bearer" header or "token" query parameter for WebSocket handshakes) on every
 * request except login/refresh, actuator and CORS preflight, then applies {@link AccessRules}.
 * 401 / 403 with JSON {error, message}. Downstream requests keep Authorization (and ?token) and get
 * X-User-Login / X-User-Role (client-supplied values are always removed).
 */
public class JwtAuthWebFilter implements WebFilter, Ordered {
    public static final String USER_LOGIN_HEADER = "X-User-Login";
    public static final String USER_ROLE_HEADER = "X-User-Role";
    /** Runs right after the CORS filter. */
    public static final int ORDER = Ordered.HIGHEST_PRECEDENCE + 10;

    private final JwtService jwtService;

    public JwtAuthWebFilter(JwtService jwtService) {
        this.jwtService = jwtService;
    }

    @Override
    public int getOrder() {
        return ORDER;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        String path = request.getPath().pathWithinApplication().value();
        if (HttpMethod.OPTIONS.equals(request.getMethod()) || AccessRules.isPublic(path)) {
            return chain.filter(stripIdentity(exchange));
        }
        String token = token(request);
        if (token == null) {
            return error(exchange, HttpStatus.UNAUTHORIZED, "Требуется авторизация");
        }
        MonitoringPrincipal principal;
        try {
            principal = jwtService.parse(token);
        } catch (JwtException | IllegalArgumentException e) {
            return error(exchange, HttpStatus.UNAUTHORIZED, "Токен недействителен или истёк");
        }
        if (principal.login() == null || principal.role() == null) {
            return error(exchange, HttpStatus.UNAUTHORIZED, "Токен недействителен");
        }
        if (AccessRules.check(path, principal.role()) == AccessRules.Access.FORBIDDEN) {
            return error(exchange, HttpStatus.FORBIDDEN, "Недостаточно прав для " + path);
        }
        ServerWebExchange mutated = exchange.mutate().request(r -> r.headers(h -> {
            h.remove(USER_LOGIN_HEADER);
            h.remove(USER_ROLE_HEADER);
            h.set(USER_LOGIN_HEADER, principal.login());
            h.set(USER_ROLE_HEADER, principal.role());
        })).build();
        return chain.filter(mutated);
    }

    static String token(ServerHttpRequest request) {
        String header = request.getHeaders().getFirst(HttpHeaders.AUTHORIZATION);
        if (header != null && header.regionMatches(true, 0, "Bearer ", 0, 7)) {
            String t = header.substring(7).trim();
            return t.isEmpty() ? null : t;
        }
        String q = request.getQueryParams().getFirst("token");
        return q == null || q.isBlank() ? null : q.trim();
    }

    private static ServerWebExchange stripIdentity(ServerWebExchange exchange) {
        HttpHeaders h = exchange.getRequest().getHeaders();
        if (!h.containsHeader(USER_LOGIN_HEADER) && !h.containsHeader(USER_ROLE_HEADER)) {
            return exchange;
        }
        return exchange.mutate().request(r -> r.headers(x -> {
            x.remove(USER_LOGIN_HEADER);
            x.remove(USER_ROLE_HEADER);
        })).build();
    }

    private static Mono<Void> error(ServerWebExchange exchange, HttpStatus status, String message) {
        ServerHttpResponse response = exchange.getResponse();
        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        String body = "{\"error\":\"" + status.name() + "\",\"message\":\"" + escape(message) + "\"}";
        DataBuffer buffer = response.bufferFactory().wrap(body.getBytes(StandardCharsets.UTF_8));
        return response.writeWith(Mono.just(buffer));
    }

    private static String escape(String s) {
        StringBuilder b = new StringBuilder();
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"' -> b.append("\\\"");
                case '\\' -> b.append("\\\\");
                default -> {
                    if (c < 0x20) {
                        b.append(String.format("\\u%04x", (int) c));
                    } else {
                        b.append(c);
                    }
                }
            }
        }
        return b.toString();
    }
}
