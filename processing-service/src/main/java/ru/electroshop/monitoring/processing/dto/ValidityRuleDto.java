package ru.electroshop.monitoring.processing.dto;

import java.math.BigDecimal;

public record ValidityRuleDto(int id, String typeCode, String parameterCode, String parameterName, String unit,
                              BigDecimal minValue, BigDecimal maxValue, BigDecimal maxRatePerMin,
                              BigDecimal stuckHours, String regulation, String clause) {
}
