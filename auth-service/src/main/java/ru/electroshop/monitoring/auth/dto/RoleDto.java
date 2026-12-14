package ru.electroshop.monitoring.auth.dto;

import ru.electroshop.monitoring.auth.entity.Role;

public record RoleDto(Integer id, String code, String name) {
    public static RoleDto of(Role r) {
        return new RoleDto(r.getId(), r.getCode(), r.getName());
    }
}
