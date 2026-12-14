package ru.electroshop.monitoring.processing.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.electroshop.monitoring.processing.dto.EventDto;
import ru.electroshop.monitoring.processing.dto.InvalidReasonDto;
import ru.electroshop.monitoring.processing.dto.MeasurementDto;
import ru.electroshop.monitoring.processing.dto.TestConditionDto;
import ru.electroshop.monitoring.processing.dto.TestNormDto;
import ru.electroshop.monitoring.processing.dto.ValidityRuleDto;
import ru.electroshop.monitoring.processing.dto.ValidityRuleUpdate;
import ru.electroshop.monitoring.processing.repository.ProcessingQueries;
import ru.electroshop.monitoring.processing.service.ValidityRuleService;

import java.time.Instant;
import java.util.List;

@RestController
@RequestMapping("/api/processing")
@Tag(name = "Обработка данных")
@PreAuthorize("hasAnyRole('OPERATOR','ENGINEER','ADMIN')")
public class ProcessingController {
    private final ProcessingQueries queries;
    private final ValidityRuleService rules;

    public ProcessingController(ProcessingQueries queries, ValidityRuleService rules) {
        this.queries = queries;
        this.rules = rules;
    }

    @GetMapping("/measurements")
    @Operation(summary = "Исходные измерения с признаком достоверности (последние limit по ts, по убыванию)")
    public List<MeasurementDto> measurements(@RequestParam(required = false) String equipmentId,
                                             @RequestParam(required = false) String parameterCode,
                                             @RequestParam(required = false) Integer channelId,
                                             @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                                             @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
                                             @RequestParam(defaultValue = "200") int limit) {
        return queries.measurements(equipmentId, parameterCode, channelId, from, to, Math.max(1, Math.min(limit, 10000)));
    }

    @GetMapping("/validity-rules")
    public List<ValidityRuleDto> validityRules() {
        return queries.validityRuleList();
    }

    @PutMapping("/validity-rules/{id}")
    @PreAuthorize("hasAnyRole('ENGINEER','ADMIN')")
    @Operation(summary = "Изменить пределы правила достоверности (null - проверка отключена)")
    public ValidityRuleDto updateValidityRule(@PathVariable int id, @Valid @RequestBody ValidityRuleUpdate update) {
        return rules.update(id, update);
    }

    @GetMapping("/invalid-reasons")
    public List<InvalidReasonDto> invalidReasons() {
        return queries.invalidReasons();
    }

    @GetMapping("/events")
    @Operation(summary = "Журнал событий АСУ ТП (сквозные КЗ и др.)")
    public List<EventDto> events(@RequestParam(required = false) String equipmentId,
                                 @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                                 @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
                                 @RequestParam(defaultValue = "200") int limit) {
        return queries.events(equipmentId, from, to, Math.max(1, Math.min(limit, 5000)));
    }

    @GetMapping("/test-conditions")
    public List<TestConditionDto> testConditions() {
        return queries.testConditionList();
    }

    @GetMapping("/test-norms")
    public List<TestNormDto> testNorms() {
        return queries.testNormList();
    }
}
