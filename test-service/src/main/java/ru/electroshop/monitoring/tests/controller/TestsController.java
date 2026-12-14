package ru.electroshop.monitoring.tests.controller;

import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.electroshop.monitoring.common.security.CurrentUser;
import ru.electroshop.monitoring.tests.dto.Dtos.CreateProtocolRequest;
import ru.electroshop.monitoring.tests.dto.Dtos.EquipmentDto;
import ru.electroshop.monitoring.tests.dto.Dtos.InstrumentDto;
import ru.electroshop.monitoring.tests.dto.Dtos.ProtocolDetailDto;
import ru.electroshop.monitoring.tests.dto.Dtos.ProtocolSummaryDto;
import ru.electroshop.monitoring.tests.dto.Dtos.ScheduleItemDto;
import ru.electroshop.monitoring.tests.dto.Dtos.TestTypeDto;
import ru.electroshop.monitoring.tests.repository.ReferenceDao;
import ru.electroshop.monitoring.tests.service.ProtocolPdfRenderer;
import ru.electroshop.monitoring.tests.service.ProtocolService;
import ru.electroshop.monitoring.tests.service.ScheduleService;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;

/** Public API of test-service (through the gateway: /api/tests/**). */
@RestController
@RequestMapping("/api/tests")
@PreAuthorize("hasAnyRole('LAB','ENGINEER','ADMIN')")
public class TestsController {
    private final ScheduleService scheduleService;
    private final ProtocolService protocols;
    private final ProtocolPdfRenderer pdf;
    private final ReferenceDao ref;

    public TestsController(ScheduleService scheduleService, ProtocolService protocols, ProtocolPdfRenderer pdf,
                           ReferenceDao ref) {
        this.scheduleService = scheduleService;
        this.protocols = protocols;
        this.pdf = pdf;
        this.ref = ref;
    }

    @GetMapping("/schedule")
    public List<ScheduleItemDto> schedule(@RequestParam(required = false) String equipmentCode,
                                          @RequestParam(required = false) String status) {
        return scheduleService.list(equipmentCode, status);
    }

    @GetMapping("/test-types")
    public List<TestTypeDto> testTypes() {
        return ref.testTypes();
    }

    @GetMapping("/instruments")
    public List<InstrumentDto> instruments() {
        return ref.instruments(LocalDate.now());
    }

    @GetMapping("/equipment")
    public List<EquipmentDto> equipment() {
        return ref.equipment();
    }

    @GetMapping("/protocols")
    public List<ProtocolSummaryDto> protocols(@RequestParam(required = false) String status,
                                              @RequestParam(required = false) String equipmentCode) {
        return protocols.list(status, equipmentCode);
    }

    @GetMapping("/protocols/{id}")
    public ProtocolDetailDto protocol(@PathVariable Integer id) {
        return protocols.detail(id);
    }

    @PostMapping("/protocols")
    @PreAuthorize("hasAnyRole('LAB','ADMIN')")
    public ResponseEntity<ProtocolDetailDto> create(@RequestBody CreateProtocolRequest req) {
        return ResponseEntity.status(HttpStatus.CREATED).body(protocols.create(req, CurrentUser.require()));
    }

    @PostMapping("/protocols/{id}/approve")
    @PreAuthorize("hasAnyRole('LAB','ADMIN')")
    public ProtocolDetailDto approve(@PathVariable Integer id) {
        return protocols.approve(id, CurrentUser.require());
    }

    @PostMapping("/protocols/{id}/revise")
    @PreAuthorize("hasAnyRole('LAB','ADMIN')")
    public ResponseEntity<ProtocolDetailDto> revise(@PathVariable Integer id, @RequestBody CreateProtocolRequest req) {
        return ResponseEntity.status(HttpStatus.CREATED).body(protocols.revise(id, req, CurrentUser.require()));
    }

    @GetMapping(value = "/protocols/{id}/pdf", produces = MediaType.APPLICATION_PDF_VALUE)
    public ResponseEntity<byte[]> pdf(@PathVariable Integer id) {
        ProtocolDetailDto p = protocols.detail(id);
        byte[] bytes = pdf.render(p);
        String file = "protocol-" + p.number() + "-r" + p.revision() + ".pdf";
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.inline().filename(file, StandardCharsets.UTF_8).build().toString())
                .contentType(MediaType.APPLICATION_PDF)
                .body(bytes);
    }
}
