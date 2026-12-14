package ru.electroshop.monitoring.diagnostics.dto;

import jakarta.validation.constraints.DecimalMin;

/** PUT /api/diagnostics/rules/{id}: fields left null are not changed. */
public record RuleUpdateRequest(Double threshold,
                                @DecimalMin("0") Double holdHours,
                                @DecimalMin(value = "0", inclusive = false) Double resetHours) {
}
