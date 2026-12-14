package ru.electroshop.monitoring.collector.dto;

public record TypeParameterDto(String typeCode, String parameterCode, String parameterName, String unit, String kind,
                               boolean isRequired, Integer displayOrder) {
}
