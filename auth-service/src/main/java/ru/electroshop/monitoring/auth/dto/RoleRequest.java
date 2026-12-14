package ru.electroshop.monitoring.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** POST /api/auth/roles (code + name); PUT /api/auth/roles/{id} changes only the name (code is ignored). */
public record RoleRequest(@Pattern(regexp = "[A-Z][A-Z0-9_]{1,39}") String code,
                          @NotBlank @Size(max = 200) String name) {
}
