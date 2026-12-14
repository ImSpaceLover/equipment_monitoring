package ru.electroshop.monitoring.gateway.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Upstream base URLs from env (defaults = compose host names), shared by the routes and the system overview. */
@Component
public class Upstreams {
    private final String auth;
    private final String collector;
    private final String test;
    private final String processing;
    private final String diagnostics;
    private final String diagnosticsWs;
    private final String ml;
    private final String report;
    private final String emulator;

    public Upstreams(@Value("${AUTH_URL:http://auth-service:8087}") String auth,
                     @Value("${COLLECTOR_URL:http://collector-service:8081}") String collector,
                     @Value("${TEST_URL:http://test-service:8082}") String test,
                     @Value("${PROCESSING_URL:http://processing-service:8083}") String processing,
                     @Value("${DIAGNOSTICS_URL:http://diagnostics-service:8084}") String diagnostics,
                     @Value("${DIAGNOSTICS_WS_URL:}") String diagnosticsWs,
                     @Value("${ML_URL:http://ml-twin:8085}") String ml,
                     @Value("${REPORT_URL:http://report-service:8086}") String report,
                     @Value("${EMULATOR_URL:http://asutp-emulator:8090}") String emulator) {
        this.auth = auth;
        this.collector = collector;
        this.test = test;
        this.processing = processing;
        this.diagnostics = diagnostics;
        this.diagnosticsWs = diagnosticsWs.isBlank() ? diagnostics.replaceFirst("^http", "ws") : diagnosticsWs;
        this.ml = ml;
        this.report = report;
        this.emulator = emulator;
    }

    public String auth() {
        return auth;
    }

    public String collector() {
        return collector;
    }

    public String test() {
        return test;
    }

    public String processing() {
        return processing;
    }

    public String diagnostics() {
        return diagnostics;
    }

    public String diagnosticsWs() {
        return diagnosticsWs;
    }

    public String ml() {
        return ml;
    }

    public String report() {
        return report;
    }

    public String emulator() {
        return emulator;
    }
}
