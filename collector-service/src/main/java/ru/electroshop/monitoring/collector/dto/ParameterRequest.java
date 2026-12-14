package ru.electroshop.monitoring.collector.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** Create (POST) or update (PUT; code is ignored) a parameter. */
public record ParameterRequest(@Size(max = 40) String code,
                               @NotBlank @Size(max = 200) String name,
                               @Size(max = 20) String unit,
                               @NotBlank @Pattern(regexp = "passport|measured|calculated|test|condition") String kind,
                               @Pattern(regexp = "numeric|text|boolean|date") String dataType) {
}
