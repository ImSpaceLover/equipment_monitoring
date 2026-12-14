package ru.electroshop.monitoring.processing.dto;

import java.math.BigDecimal;

public record TestConditionDto(int id, String testTypeCode, String parameterCode, String parameterName, String unit,
                               BigDecimal minValue, BigDecimal maxValue, String regulation, String clause) {
}
