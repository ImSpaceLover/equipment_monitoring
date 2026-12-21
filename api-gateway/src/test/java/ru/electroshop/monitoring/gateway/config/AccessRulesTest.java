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
            "/api/emulator/scenarios, DEMO, ALLOWED",
            "/api/emulator, DEMO, ALLOWED",
            "/api/emulator/scenarios, ENGINEER, FORBIDDEN",
            "/api/emulator/scenarios, OPERATOR, FORBIDDEN",
            "/api/diagnostics/equipment, DEMO, ALLOWED",
            "/api/diagnostics/warnings, DEMO, ALLOWED",
            "/api/diagnostics/thermal/1/explain, DEMO, ALLOWED",
            "/ws, DEMO, ALLOWED",
            "/api/auth/me, DEMO, ALLOWED",
            "/api/auth/users, DEMO, FORBIDDEN",
            "/api/admin/system, DEMO, FORBIDDEN",
            "/api/admin/system, ENGINEER, FORBIDDEN",
            "/api/admin/system, ADMIN, ALLOWED",
            "/api/admin/sql/tables, ADMIN, ALLOWED",
            "/api/admin/sql/query, ADMIN, ALLOWED",
            "/api/admin/sql/query, OPERATOR, FORBIDDEN",
            "/api/admin/sql/tables, ENGINEER, FORBIDDEN",
            "/api/admin/sql/query, LAB, FORBIDDEN",
            "/api/admin/sql/query, DEMO, FORBIDDEN",
            "/api/collector/channels, DEMO, FORBIDDEN",
            "/api/processing/events, DEMO, FORBIDDEN",
            "/api/tests/protocols, DEMO, FORBIDDEN",
            "/api/ml/model, DEMO, FORBIDDEN",
            "/api/reports, DEMO, FORBIDDEN",
            "/api/work-orders, DEMO, FORBIDDEN",
            "/api/emulator/scenarios, LAB, FORBIDDEN",
            "/api/emulator/scenarios, ADMIN, ALLOWED",
            "/api/testsX, OPERATOR, ALLOWED",
            "/api/auth/users/, ENGINEER, FORBIDDEN"
    })
    void matrix(String path, String role, AccessRules.Access expected) {
        assertThat(AccessRules.check(path, role)).isEqualTo(expected);
    }
}
