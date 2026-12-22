package ru.electroshop.monitoring.gateway.config;

import ru.electroshop.monitoring.common.model.Roles;

import java.util.List;
import java.util.Set;

/**
 * Role matrix of docs/DESIGN.md section 8, checked by path prefix (first match wins). ADMIN is allowed everywhere.
 */
public final class AccessRules {

    /** Result of the check for a request path. */
    public enum Access { PUBLIC, ALLOWED, FORBIDDEN }

    /** Roles allowed for a path prefix; an empty set means "any authenticated role". */
    record Rule(String prefix, Set<String> roles) {
        boolean matches(String path) {
            return path.equals(prefix) || path.startsWith(prefix + "/");
        }
    }

    private static final Set<String> ANY = Set.of();

    /** Exact public paths (no token needed); /api/auth/refresh checks the token itself in auth-service. */
    static final Set<String> PUBLIC_PATHS = Set.of("/api/auth/login", "/api/auth/refresh");

    static final List<Rule> RULES = List.of(
            new Rule("/api/auth/me", ANY),
            new Rule("/api/auth", Set.of(Roles.ADMIN)),
            new Rule("/api/audit", Set.of(Roles.ADMIN)),
            new Rule("/api/admin", Set.of(Roles.ADMIN)),
            new Rule("/api/collector", Set.of(Roles.OPERATOR, Roles.ENGINEER)),
            new Rule("/api/processing", Set.of(Roles.OPERATOR, Roles.ENGINEER)),
            new Rule("/api/tests", Set.of(Roles.LAB, Roles.ENGINEER)),
            // engineer monitor read model (Cobalt ENG-03): before the broad diagnostics rule
            new Rule("/api/diagnostics/monitor", Set.of(Roles.ENGINEER, Roles.ADMIN)),
            new Rule("/api/diagnostics", ANY),
            new Rule("/ws", ANY),
            new Rule("/api/ml", Set.of(Roles.ENGINEER)),
            new Rule("/api/reports", Set.of(Roles.ENGINEER)),
            new Rule("/api/work-orders", Set.of(Roles.ENGINEER)),
            new Rule("/api/emulator", Set.of(Roles.DEMO)));

    private AccessRules() {
    }

    /** True for paths that need no token: login, refresh, actuator. */
    public static boolean isPublic(String path) {
        String p = trimTrailingSlash(path);
        return PUBLIC_PATHS.contains(p) || p.equals("/actuator") || p.startsWith("/actuator/");
    }

    /** Role check for an authenticated user. Paths outside the table: any authenticated role. */
    public static Access check(String path, String role) {
        String p = trimTrailingSlash(path);
        if (isPublic(p)) {
            return Access.PUBLIC;
        }
        if (Roles.ADMIN.equals(role)) {
            return Access.ALLOWED;
        }
        for (Rule r : RULES) {
            if (r.matches(p)) {
                return r.roles().isEmpty() || r.roles().contains(role) ? Access.ALLOWED : Access.FORBIDDEN;
            }
        }
        return Access.ALLOWED;
    }

    private static String trimTrailingSlash(String path) {
        if (path == null || path.isEmpty()) {
            return "/";
        }
        return path.length() > 1 && path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
    }
}
