package ru.electroshop.monitoring.processing.dto;

import java.math.BigDecimal;

public record TestNormDto(int id, String testTypeCode, String typeCode, String parameterCode, String parameterName,
                          String unit, BigDecimal minValue, BigDecimal maxValue, String regulation, String clause) {
}
