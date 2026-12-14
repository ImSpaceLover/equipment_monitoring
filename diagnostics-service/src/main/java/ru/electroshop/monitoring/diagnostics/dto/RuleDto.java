package ru.electroshop.monitoring.diagnostics.dto;

/** Warning rule row (GET /api/diagnostics/rules). */
public record RuleDto(Integer id, Integer typeId, String parameterCode, String parameterName, Integer level,
                      String comparison, Double threshold, Double holdHours, Double resetHours,
                      Integer regulationId, String clause) {
}
