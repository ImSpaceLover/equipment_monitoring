package ru.electroshop.monitoring.auth.dto;

import jakarta.validation.constraints.Size;

/** All fields optional; password, if present, replaces the current one. */
public record UpdateUserRequest(@Size(min = 1, max = 200) String fullName,
                                String roleCode,
                                Boolean isActive,
                                @Size(min = 3, max = 72) String password) {
}
