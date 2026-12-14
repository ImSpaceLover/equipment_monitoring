package ru.electroshop.monitoring.auth.dto;

import ru.electroshop.monitoring.auth.entity.AppUser;

/** User without password hash. */
public record UserDto(Integer id, String login, String fullName, String role, String roleName, boolean isActive) {
    public static UserDto of(AppUser u) {
        return new UserDto(u.getId(), u.getLogin(), u.getFullName(), u.getRole().getCode(), u.getRole().getName(),
                u.isActive());
    }
}
