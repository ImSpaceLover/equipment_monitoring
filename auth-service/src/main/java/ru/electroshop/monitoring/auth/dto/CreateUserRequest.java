package ru.electroshop.monitoring.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record CreateUserRequest(@NotBlank @Pattern(regexp = "[A-Za-z0-9._-]{2,60}") String login,
                                @NotBlank @Size(max = 200) String fullName,
                                @NotBlank String roleCode,
                                @NotBlank @Size(min = 3, max = 72) String password,
                                Boolean isActive) {
}
