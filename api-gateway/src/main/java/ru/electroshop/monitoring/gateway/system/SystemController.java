package ru.electroshop.monitoring.gateway.system;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;
import ru.electroshop.monitoring.common.model.Roles;
import ru.electroshop.monitoring.gateway.config.JwtAuthWebFilter;

import java.util.List;

/**
 * GET /api/admin/system: health of every upstream service, answered by the gateway itself (ADMIN only:
 * {@link ru.electroshop.monitoring.gateway.config.AccessRules} rule /api/admin, checked again here on the role the
 * JWT filter put into X-User-Role).
 */
@RestController
public class SystemController {
    private final SystemHealthService health;

    public SystemController(SystemHealthService health) {
        this.health = health;
    }

    @GetMapping("/api/admin/system")
    public Mono<List<ServiceStatus>> system(
            @RequestHeader(value = JwtAuthWebFilter.USER_ROLE_HEADER, required = false) String role) {
        if (!Roles.ADMIN.equals(role)) {
            return Mono.error(new ResponseStatusException(HttpStatus.FORBIDDEN, "ADMIN only"));
        }
        return health.check();
    }
}
