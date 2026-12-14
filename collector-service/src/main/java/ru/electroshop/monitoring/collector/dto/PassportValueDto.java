package ru.electroshop.monitoring.collector.dto;

import java.math.BigDecimal;
import java.time.Instant;

/** Current value (valid_to is null) of a static parameter of an equipment. */
public record PassportValueDto(String parameterCode, String parameterName, String unit, String kind,
                               BigDecimal valueNum, String valueText, Instant validFrom, String source) {
}
