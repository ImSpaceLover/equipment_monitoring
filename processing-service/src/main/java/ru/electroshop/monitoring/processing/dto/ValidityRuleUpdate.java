package ru.electroshop.monitoring.processing.dto;

import jakarta.validation.constraints.PositiveOrZero;

import java.math.BigDecimal;

/** New limits of a validity rule; null = check disabled. */
public record ValidityRuleUpdate(BigDecimal minValue, BigDecimal maxValue,
                                 @PositiveOrZero BigDecimal maxRatePerMin, @PositiveOrZero BigDecimal stuckHours) {
}
