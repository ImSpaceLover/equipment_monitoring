package ru.electroshop.monitoring.collector.dto;

import java.time.LocalDate;
import java.util.List;

/** Equipment; passport is filled only by GET /api/collector/equipment/{code}. */
public record EquipmentDto(int id, String code, String name, String typeCode, String typeName, String parentCode,
                           String location, LocalDate commissionedAt, String status, List<PassportValueDto> passport) {
}
