package ru.electroshop.monitoring.collector.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.electroshop.monitoring.collector.dto.ChannelStatusDto;
import ru.electroshop.monitoring.collector.dto.ConnectionDto;
import ru.electroshop.monitoring.collector.dto.FailureDto;
import ru.electroshop.monitoring.collector.dto.SessionDto;
import ru.electroshop.monitoring.collector.repository.CollectorQueries;
import ru.electroshop.monitoring.collector.service.FailureService;
import ru.electroshop.monitoring.collector.service.StatusService;
import ru.electroshop.monitoring.common.security.CurrentUser;

import java.util.List;
import java.util.Set;

@RestController
@RequestMapping("/api/collector")
@Tag(name = "Сбор данных и сбои ИС")
@PreAuthorize("hasAnyRole('OPERATOR','ENGINEER','ADMIN')")
public class CollectorController {
    private static final Set<String> STATUSES = Set.of("open", "resolved", "closed", "all");
    private final StatusService status;
    private final FailureService failures;
    private final CollectorQueries queries;

    public CollectorController(StatusService status, FailureService failures, CollectorQueries queries) {
        this.status = status;
        this.failures = failures;
        this.queries = queries;
    }

    @GetMapping("/channels")
    @Operation(summary = "Таблица каналов: последнее значение, возраст данных, состояние ok/late/no_data")
    public List<ChannelStatusDto> channels(@RequestParam(required = false) String equipmentId) {
        return status.channels(equipmentId);
    }

    @GetMapping("/connections")
    @Operation(summary = "Подключения к АСУ ТП и их состояние")
    public List<ConnectionDto> connections() {
        return status.connections();
    }

    @GetMapping("/sessions")
    @Operation(summary = "Журнал сеансов связи")
    public List<SessionDto> sessions(@RequestParam(required = false) Integer connectionId,
                                     @RequestParam(defaultValue = "100") int limit) {
        return queries.sessions(connectionId, clamp(limit));
    }

    @GetMapping("/failures")
    @Operation(summary = "Сбои ИС; status = open | resolved | closed | all")
    public List<FailureDto> failures(@RequestParam(defaultValue = "all") String status,
                                     @RequestParam(defaultValue = "200") int limit) {
        if (!STATUSES.contains(status)) {
            throw new IllegalArgumentException("status: open | resolved | closed | all");
        }
        return queries.failures(status, clamp(limit));
    }

    @PostMapping("/failures/{id}/confirm")
    @Operation(summary = "Подтвердить устранение сбоя (статус closed)")
    public FailureDto confirm(@PathVariable long id) {
        return failures.confirm(id, CurrentUser.get().orElse(null));
    }

    private static int clamp(int limit) {
        return Math.max(1, Math.min(limit, 2000));
    }
}
