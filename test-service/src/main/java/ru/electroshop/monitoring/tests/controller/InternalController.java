package ru.electroshop.monitoring.tests.controller;

import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.electroshop.monitoring.tests.dto.Dtos.NextDateRequest;
import ru.electroshop.monitoring.tests.dto.Dtos.ProtocolDetailDto;
import ru.electroshop.monitoring.tests.dto.Dtos.ScheduleItemDto;
import ru.electroshop.monitoring.tests.dto.Dtos.ValidationRequest;
import ru.electroshop.monitoring.tests.service.ProtocolService;
import ru.electroshop.monitoring.tests.service.ScheduleService;

/** Service-to-service API (compose network only, not routed by the gateway, no auth). DESIGN section 8. */
@RestController
@RequestMapping("/internal")
public class InternalController {
    private final ProtocolService protocols;
    private final ScheduleService schedule;

    public InternalController(ProtocolService protocols, ScheduleService schedule) {
        this.protocols = protocols;
        this.schedule = schedule;
    }

    /** processing-service -> result of the check of conditions / instrument / unit ranges. */
    @PostMapping("/protocols/{id}/validation")
    public ProtocolDetailDto validation(@PathVariable Integer id, @RequestBody ValidationRequest req) {
        return protocols.applyValidation(id, req);
    }

    /** report-service -> work order extra_test moves the next date of the schedule item. */
    @PostMapping("/schedule/{equipmentTestTypeId}/next-date")
    public ScheduleItemDto nextDate(@PathVariable Integer equipmentTestTypeId, @RequestBody NextDateRequest req) {
        return schedule.setNextDate(equipmentTestTypeId, req);
    }
}
