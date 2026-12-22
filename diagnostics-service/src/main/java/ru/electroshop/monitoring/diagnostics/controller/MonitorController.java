package ru.electroshop.monitoring.diagnostics.controller;

import io.swagger.v3.oas.annotations.Operation;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.electroshop.monitoring.diagnostics.dto.MonitorContextDto;
import ru.electroshop.monitoring.diagnostics.dto.MonitorSeriesDto;
import ru.electroshop.monitoring.diagnostics.dto.MonitorSeriesRequest;
import ru.electroshop.monitoring.diagnostics.dto.MonitorSnapshotDto;
import ru.electroshop.monitoring.diagnostics.service.MonitorQueryService;

/**
 * Engineer monitor read model /api/diagnostics/monitor/** (Cobalt API-01..03). ENGINEER and ADMIN only: enforced
 * here as well as at the gateway (ENG-03). Errors are {code, message, field, correlationId}
 * ({@link MonitorExceptionHandler}).
 */
@RestController
@RequestMapping("/api/diagnostics/monitor")
@PreAuthorize("hasAnyRole('ENGINEER','ADMIN')")
public class MonitorController {
    private final MonitorQueryService monitor;

    public MonitorController(MonitorQueryService monitor) {
        this.monitor = monitor;
    }

    @Operation(summary = "Fleet snapshot: every accessible TSN with warning counts, latest sample time and the "
            + "requested fields (19 keys, comma separated; empty = fixed columns only); unknown key -> 400")
    @GetMapping("/snapshot")
    public MonitorSnapshotDto snapshot(@RequestParam(required = false) String fields) {
        return monitor.snapshot(MonitorQueryService.parseFields(fields));
    }

    @Operation(summary = "Selected TSN: rated power, per-key extents and cadences, watermark, open warnings "
            + "(limit 1..500, default 100, opaque cursor) with linked ML evidence; unknown TSN -> 404")
    @GetMapping("/{equipmentId}/context")
    public MonitorContextDto context(@PathVariable String equipmentId,
                                     @RequestParam(required = false) Integer limit,
                                     @RequestParam(required = false) String cursor) {
        return monitor.context(equipmentId, limit, cursor);
    }

    @Operation(summary = "Batched trend series of one TSN (read-only): windows [from, to) with keys, step and "
            + "point budget; 400 malformed / unknown key, 404 unknown TSN, 422 invalid window or resolution")
    @PostMapping("/{equipmentId}/series")
    public MonitorSeriesDto series(@PathVariable String equipmentId, @RequestBody(required = false)
                                   MonitorSeriesRequest request) {
        return monitor.series(equipmentId, request);
    }
}
