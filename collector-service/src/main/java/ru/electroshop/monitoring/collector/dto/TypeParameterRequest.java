package ru.electroshop.monitoring.collector.dto;

import jakarta.validation.constraints.NotBlank;

public record TypeParameterRequest(@NotBlank String parameterCode, Boolean isRequired, Integer displayOrder) {
}
