package ru.electroshop.monitoring.gateway.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.filter.factory.DedupeResponseHeaderGatewayFilterFactory.Strategy;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.cloud.gateway.route.builder.GatewayFilterSpec;
import org.springframework.cloud.gateway.route.builder.RouteLocatorBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.reactive.CorsWebFilter;
import org.springframework.web.cors.reactive.UrlBasedCorsConfigurationSource;
import ru.electroshop.monitoring.common.security.JwtService;

import java.util.List;

/** Routes of docs/DESIGN.md section 8; upstream URLs come from env (defaults = compose host names). */
@Configuration
public class GatewayConfig {

    @Bean
    public RouteLocator routes(RouteLocatorBuilder builder,
                               @Value("${AUTH_URL:http://auth-service:8087}") String auth,
                               @Value("${COLLECTOR_URL:http://collector-service:8081}") String collector,
                               @Value("${TEST_URL:http://test-service:8082}") String test,
                               @Value("${PROCESSING_URL:http://processing-service:8083}") String processing,
                               @Value("${DIAGNOSTICS_URL:http://diagnostics-service:8084}") String diagnostics,
                               @Value("${DIAGNOSTICS_WS_URL:}") String diagnosticsWs,
                               @Value("${ML_URL:http://ml-twin:8085}") String ml,
                               @Value("${REPORT_URL:http://report-service:8086}") String report,
                               @Value("${EMULATOR_URL:http://asutp-emulator:8090}") String emulator) {
        String ws = diagnosticsWs.isBlank() ? diagnostics.replaceFirst("^http", "ws") : diagnosticsWs;
        return builder.routes()
                .route("auth", r -> r.path("/api/auth/**", "/api/audit", "/api/audit/**", "/api/admin/**")
                        .filters(GatewayConfig::common).uri(auth))
                .route("collector", r -> r.path("/api/collector/**").filters(GatewayConfig::common).uri(collector))
                .route("tests", r -> r.path("/api/tests/**").filters(GatewayConfig::common).uri(test))
                .route("processing", r -> r.path("/api/processing/**").filters(GatewayConfig::common).uri(processing))
                .route("diagnostics", r -> r.path("/api/diagnostics/**").filters(GatewayConfig::common).uri(diagnostics))
                .route("diagnostics-ws", r -> r.path("/ws", "/ws/**").uri(ws))
                .route("ml-twin", r -> r.path("/api/ml/**")
                        .filters(f -> common(f).stripPrefix(1)).uri(ml))
                .route("reports", r -> r.path("/api/reports/**", "/api/work-orders/**")
                        .filters(GatewayConfig::common).uri(report))
                .route("emulator", r -> r.path("/api/emulator", "/api/emulator/**")
                        .filters(f -> common(f).rewritePath("^/api/emulator/?(?<rest>.*)$", "/${rest}"))
                        .uri(emulator))
                .build();
    }

    /** CORS is answered by the gateway; duplicates added by upstream services are removed. */
    private static GatewayFilterSpec common(GatewayFilterSpec f) {
        return f.dedupeResponseHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN + " "
                + HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS, Strategy.RETAIN_FIRST.name());
    }

    @Bean
    public JwtAuthWebFilter jwtAuthWebFilter(JwtService jwtService) {
        return new JwtAuthWebFilter(jwtService);
    }

    /** Frontend (nginx on another port) may call /api/** and /ws from any origin; auth is a Bearer header. */
    @Bean
    @Order(Ordered.HIGHEST_PRECEDENCE)
    public CorsWebFilter corsWebFilter() {
        CorsConfiguration c = new CorsConfiguration();
        c.setAllowedOriginPatterns(List.of("*"));
        c.setAllowedMethods(List.of("*"));
        c.setAllowedHeaders(List.of("*"));
        c.setExposedHeaders(List.of(HttpHeaders.CONTENT_DISPOSITION));
        c.setAllowCredentials(false);
        c.setMaxAge(3600L);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/**", c);
        source.registerCorsConfiguration("/ws", c);
        source.registerCorsConfiguration("/ws/**", c);
        return new CorsWebFilter(source);
    }
}
