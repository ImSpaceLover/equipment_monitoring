package ru.electroshop.monitoring.collector.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import ru.electroshop.monitoring.collector.dto.EquipmentDto;
import ru.electroshop.monitoring.collector.dto.EquipmentRequest;
import ru.electroshop.monitoring.collector.dto.EquipmentTypeDto;
import ru.electroshop.monitoring.collector.dto.ParameterDto;
import ru.electroshop.monitoring.collector.dto.ParameterRequest;
import ru.electroshop.monitoring.collector.dto.PassportValueDto;
import ru.electroshop.monitoring.collector.dto.PassportValueRequest;
import ru.electroshop.monitoring.collector.dto.TypeParameterDto;
import ru.electroshop.monitoring.collector.dto.TypeParameterRequest;
import ru.electroshop.monitoring.collector.service.ConfigurationService;

import java.util.List;

/** Configuration ("Настройка" of the engineer): read for OPERATOR/ENGINEER/ADMIN, changes for ENGINEER/ADMIN. */
@RestController
@RequestMapping("/api/collector")
@Tag(name = "Настройка справочников оборудования и параметров")
@PreAuthorize("hasAnyRole('OPERATOR','ENGINEER','ADMIN')")
public class ConfigurationController {
    private static final String EDIT = "hasAnyRole('ENGINEER','ADMIN')";
    private final ConfigurationService config;

    public ConfigurationController(ConfigurationService config) {
        this.config = config;
    }

    @GetMapping("/equipment-types")
    public List<EquipmentTypeDto> equipmentTypes() {
        return config.equipmentTypes();
    }

    @GetMapping("/equipment-types/{typeCode}/parameters")
    @Operation(summary = "Шаблон параметров типа оборудования")
    public List<TypeParameterDto> typeParameters(@PathVariable String typeCode) {
        return config.typeParameters(typeCode);
    }

    @PostMapping("/equipment-types/{typeCode}/parameters")
    @PreAuthorize(EDIT)
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Добавить параметр в шаблон типа (создаёт equipment_parameter у оборудования этого типа)")
    public List<TypeParameterDto> addTypeParameter(@PathVariable String typeCode,
                                                   @Valid @RequestBody TypeParameterRequest request) {
        return config.addTypeParameter(typeCode, request);
    }

    @DeleteMapping("/equipment-types/{typeCode}/parameters/{parameterCode}")
    @PreAuthorize(EDIT)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeTypeParameter(@PathVariable String typeCode, @PathVariable String parameterCode) {
        config.removeTypeParameter(typeCode, parameterCode);
    }

    @GetMapping("/equipment")
    public List<EquipmentDto> equipment() {
        return config.equipmentList();
    }

    @GetMapping("/equipment/{code}")
    @Operation(summary = "Оборудование с текущими паспортными значениями")
    public EquipmentDto equipment(@PathVariable String code) {
        return config.equipment(code);
    }

    @PostMapping("/equipment")
    @PreAuthorize(EDIT)
    @ResponseStatus(HttpStatus.CREATED)
    public EquipmentDto createEquipment(@Valid @RequestBody EquipmentRequest request) {
        return config.createEquipment(request);
    }

    @PutMapping("/equipment/{code}")
    @PreAuthorize(EDIT)
    public EquipmentDto updateEquipment(@PathVariable String code, @Valid @RequestBody EquipmentRequest request) {
        return config.updateEquipment(code, request);
    }

    @GetMapping("/equipment/{code}/passport")
    public List<PassportValueDto> passport(@PathVariable String code) {
        return config.passport(code);
    }

    @PutMapping("/equipment/{code}/passport/{parameterCode}")
    @PreAuthorize(EDIT)
    @Operation(summary = "Новое значение паспортного параметра (история: valid_to старого значения = now, source manual)")
    public List<PassportValueDto> setPassportValue(@PathVariable String code, @PathVariable String parameterCode,
                                                   @RequestBody PassportValueRequest request) {
        return config.setPassportValue(code, parameterCode, request.value());
    }

    @GetMapping("/parameters")
    public List<ParameterDto> parameters() {
        return config.parameters();
    }

    @PostMapping("/parameters")
    @PreAuthorize(EDIT)
    @ResponseStatus(HttpStatus.CREATED)
    public ParameterDto createParameter(@Valid @RequestBody ParameterRequest request) {
        return config.createParameter(request);
    }

    @PutMapping("/parameters/{code}")
    @PreAuthorize(EDIT)
    public ParameterDto updateParameter(@PathVariable String code, @Valid @RequestBody ParameterRequest request) {
        return config.updateParameter(code, request);
    }
}
