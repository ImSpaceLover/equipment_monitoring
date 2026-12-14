package ru.electroshop.monitoring.collector.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;

/** Create (POST) or update (PUT; typeCode and code are ignored) an equipment. */
public record EquipmentRequest(String typeCode,
                               @Size(max = 60) String code,
                               @NotBlank @Size(max = 200) String name,
                               @Size(max = 300) String location,
                               LocalDate commissionedAt,
                               @Pattern(regexp = "in_service|reserve|repair|decommissioned") String status,
                               String parentCode) {
}
