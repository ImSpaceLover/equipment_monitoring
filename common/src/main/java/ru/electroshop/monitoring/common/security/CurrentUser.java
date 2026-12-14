package ru.electroshop.monitoring.common.security;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Optional;

/** Access to the user of the current HTTP request (servlet services). */
public final class CurrentUser {
    private CurrentUser() {
    }

    public static Optional<MonitoringPrincipal> get() {
        Authentication a = SecurityContextHolder.getContext().getAuthentication();
        if (a != null && a.getPrincipal() instanceof MonitoringPrincipal p) {
            return Optional.of(p);
        }
        return Optional.empty();
    }

    public static MonitoringPrincipal require() {
        return get().orElseThrow(() -> new IllegalStateException("No authenticated user"));
    }
}
