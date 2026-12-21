package ru.electroshop.monitoring.diagnostics.controller;

import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import ru.electroshop.monitoring.common.security.CurrentUser;
import ru.electroshop.monitoring.common.security.MonitoringPrincipal;
import ru.electroshop.monitoring.diagnostics.dto.DataExtentDto;
import ru.electroshop.monitoring.diagnostics.dto.EquipmentStateDto;
import ru.electroshop.monitoring.diagnostics.dto.ExplainDto;
import ru.electroshop.monitoring.diagnostics.dto.MethodDto;
import ru.electroshop.monitoring.diagnostics.dto.MlHistoryDto;
import ru.electroshop.monitoring.diagnostics.dto.RegulationDto;
import ru.electroshop.monitoring.diagnostics.dto.RuleDto;
import ru.electroshop.monitoring.diagnostics.dto.RuleUpdateRequest;
import ru.electroshop.monitoring.diagnostics.dto.ThermalHistoryDto;
import ru.electroshop.monitoring.diagnostics.dto.WarningDto;
import ru.electroshop.monitoring.diagnostics.repository.WarningQueryRepository;
import ru.electroshop.monitoring.diagnostics.service.CatalogService;
import ru.electroshop.monitoring.diagnostics.service.DiagnosticsQueryService;
import ru.electroshop.monitoring.diagnostics.service.WarningService;

import java.time.Instant;
import java.util.List;

/** REST API /api/diagnostics/** (any authenticated role unless noted). */
@RestController
@RequestMapping("/api/diagnostics")
@PreAuthorize("isAuthenticated()")
public class DiagnosticsController {
    private final DiagnosticsQueryService queries;
    private final WarningService warnings;
    private final WarningQueryRepository warningQueries;
    private final CatalogService catalog;

    public DiagnosticsController(DiagnosticsQueryService queries, WarningService warnings,
                                 WarningQueryRepository warningQueries, CatalogService catalog) {
        this.queries = queries;
        this.warnings = warnings;
        this.warningQueries = warningQueries;
        this.catalog = catalog;
    }

    @Operation(summary = "TSN cards: latest thermal state, warning level and ML residual")
    @GetMapping("/equipment")
    public List<EquipmentStateDto> equipment() {
        return queries.equipmentStates();
    }

    @Operation(summary = "Thermal series (calc_value + TOP_OIL/AMBIENT/I_HV measurements), <= ~2000 points; "
            + "default: last N model hours before the latest calculation")
    @GetMapping("/thermal/{equipmentId}/history")
    public ThermalHistoryDto thermalHistory(@PathVariable String equipmentId,
                                            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                                            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
                                            @RequestParam(required = false, defaultValue = "24") Integer hours) {
        return queries.thermalHistory(equipmentId, from, to, hours);
    }

    @Operation(summary = "Model-time span of the stored data: first/last thermal calculation minute (from, to) "
            + "and first/last ML hour (mlFrom, mlTo); null when there is none")
    @GetMapping("/thermal/{equipmentId}/extent")
    public DataExtentDto extent(@PathVariable String equipmentId) {
        return queries.extent(equipmentId);
    }

    @Operation(summary = "ML residual series: hourly prediction, measured TOP_OIL, E, level; long ranges are "
            + "bucketed to <= ~2000 points (mean prediction/measurement, highest level of the bucket)")
    @GetMapping("/ml/{equipmentId}/history")
    public MlHistoryDto mlHistory(@PathVariable String equipmentId,
                                  @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                                  @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
                                  @RequestParam(required = false, defaultValue = "24") Integer hours) {
        return queries.mlHistory(equipmentId, from, to, hours);
    }

    @Operation(summary = "Full IEC 60076-7 calculation of one model minute (ts omitted: latest minute)")
    @GetMapping("/thermal/{equipmentId}/explain")
    public ExplainDto explain(@PathVariable String equipmentId,
                              @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant ts) {
        return queries.explain(equipmentId, ts);
    }

    @Operation(summary = "Warnings, newest first; status = active | acknowledged | reset | open | all (default all); "
            + "from/to filter raised_at (model time); limit 1..5000 (default 500)")
    @GetMapping("/warnings")
    public List<WarningDto> warnings(@RequestParam(required = false, defaultValue = "all") String status,
                                     @RequestParam(required = false) String equipmentId,
                                     @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                                     @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
                                     @RequestParam(required = false, defaultValue = "500") Integer limit) {
        List<String> statuses = switch (status.toLowerCase()) {
            case "all" -> null;
            case "open" -> List.of("active", "acknowledged");
            case "active", "acknowledged", "reset" -> List.of(status.toLowerCase());
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "status must be active|acknowledged|reset|open|all");
        };
        return warningQueries.find(statuses, equipmentId, from, to, Math.max(1, Math.min(limit, 5000)));
    }

    @Operation(summary = "Acknowledge a warning (ENGINEER, OPERATOR, ADMIN)")
    @PostMapping("/warnings/{id}/ack")
    @PreAuthorize("hasAnyRole('ENGINEER','OPERATOR','ADMIN')")
    public WarningDto ack(@PathVariable long id, @RequestParam(required = false) Integer expectedLevel) {
        MonitoringPrincipal p = CurrentUser.require();
        return warnings.acknowledge(id, p.userId(), p.login(), expectedLevel);
    }

    @GetMapping("/rules")
    public List<RuleDto> rules() {
        return catalog.rules();
    }

    @Operation(summary = "Change threshold / hold_hours / reset_hours of a warning rule (ENGINEER, ADMIN)")
    @PutMapping("/rules/{id}")
    @PreAuthorize("hasAnyRole('ENGINEER','ADMIN')")
    public RuleDto updateRule(@PathVariable int id, @Valid @RequestBody RuleUpdateRequest req) {
        return catalog.updateRule(id, req);
    }

    @GetMapping("/methods")
    public List<MethodDto> methods() {
        return catalog.methods();
    }

    @GetMapping("/regulations")
    public List<RegulationDto> regulations() {
        return catalog.regulations();
    }
}
