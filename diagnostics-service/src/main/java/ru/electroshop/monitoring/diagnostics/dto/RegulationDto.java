package ru.electroshop.monitoring.diagnostics.dto;

import java.time.LocalDate;

public record RegulationDto(Integer id, String code, String title, String edition, LocalDate validFrom) {
}
