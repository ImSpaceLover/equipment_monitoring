package ru.electroshop.monitoring.gateway.config;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

class AccessRulesTest {
    @ParameterizedTest(name = "{0} as {1} -> {2}")
    @CsvSource({
            "/api/auth/login, LAB, PUBLIC",
            "/api/auth/refresh, LAB, PUBLIC",
            "/actuator/health, LAB, PUBLIC",
            "/api/auth/me, LAB, ALLOWED",
            "/api/auth/me, OPERATOR, ALLOWED",
            "/api/auth/users, ENGINEER, FORBIDDEN",
            "/api/auth/users/1, ADMIN, ALLOWED",
            "/api/auth/roles, LAB, FORBIDDEN",
            "/api/audit, ENGINEER, FORBIDDEN",
            "/api/audit, ADMIN, ALLOWED",
            "/api/admin/backup, OPERATOR, FORBIDDEN",
            "/api/collector/connections, OPERATOR, ALLOWED",
            "/api/collector/connections, ENGINEER, ALLOWED",
            "/api/collector/connections, LAB, FORBIDDEN",
            "/api/processing/failures, OPERATOR, ALLOWED",
            "/api/processing/failures, LAB, FORBIDDEN",
            "/api/tests/schedule, LAB, ALLOWED",
            "/api/tests/schedule, ENGINEER, ALLOWED",
            "/api/tests/schedule, OPERATOR, FORBIDDEN",
            "/api/diagnostics/equipment, LAB, ALLOWED",
            "/api/diagnostics/equipment, OPERATOR, ALLOWED",
            "/ws, LAB, ALLOWED",
            "/ws/info, OPERATOR, ALLOWED",
            "/api/ml/train, ENGINEER, ALLOWED",
            "/api/ml/train, OPERATOR, FORBIDDEN",
            "/api/reports/1, ENGINEER, ALLOWED",
            "/api/reports/1, LAB, FORBIDDEN",
            "/api/work-orders, OPERATOR, FORBIDDEN",
            "/api/emulator/scenarios, ENGINEER, ALLOWED",
            "/api/emulator/scenarios, LAB, FORBIDDEN",
            "/api/emulator/scenarios, ADMIN, ALLOWED",
            "/api/testsX, OPERATOR, ALLOWED",
            "/api/auth/users/, ENGINEER, FORBIDDEN"
    })
    void matrix(String path, String role, AccessRules.Access expected) {
        assertThat(AccessRules.check(path, role)).isEqualTo(expected);
    }
}
