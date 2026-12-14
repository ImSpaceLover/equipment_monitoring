package ru.electroshop.monitoring.reports.controller;

import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ru.electroshop.monitoring.common.security.CurrentUser;
import ru.electroshop.monitoring.reports.dto.ReportDtos.CreateReportRequest;
import ru.electroshop.monitoring.reports.dto.ReportDtos.CreateWorkOrderRequest;
import ru.electroshop.monitoring.reports.dto.ReportDtos.ReportContent;
import ru.electroshop.monitoring.reports.dto.ReportDtos.ReportSummaryDto;
import ru.electroshop.monitoring.reports.dto.ReportDtos.WorkOrderDto;
import ru.electroshop.monitoring.reports.dto.ReportDtos.WorkOrderStatusRequest;
import ru.electroshop.monitoring.reports.service.ReportDocxRenderer;
import ru.electroshop.monitoring.reports.service.ReportPdfRenderer;
import ru.electroshop.monitoring.reports.service.ReportService;
import ru.electroshop.monitoring.reports.service.WorkOrderService;

import java.nio.charset.StandardCharsets;
import java.util.List;

/** Reports and work orders (through the gateway: /api/reports/**, /api/work-orders/**). Roles ENGINEER, ADMIN. */
@RestController
@PreAuthorize("hasAnyRole('ENGINEER','ADMIN')")
public class ReportController {
    public static final String DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document";

    private final ReportService reports;
    private final WorkOrderService workOrders;
    private final ReportPdfRenderer pdf;
    private final ReportDocxRenderer docx;

    public ReportController(ReportService reports, WorkOrderService workOrders, ReportPdfRenderer pdf,
                            ReportDocxRenderer docx) {
        this.reports = reports;
        this.workOrders = workOrders;
        this.pdf = pdf;
        this.docx = docx;
    }

    @PostMapping("/api/reports")
    public ResponseEntity<ReportContent> create(@RequestBody(required = false) CreateReportRequest req) {
        return ResponseEntity.status(HttpStatus.CREATED).body(reports.create(req, CurrentUser.require()));
    }

    @GetMapping("/api/reports")
    public List<ReportSummaryDto> list() {
        return reports.list();
    }

    @GetMapping("/api/reports/{id}")
    public ReportContent get(@PathVariable Integer id) {
        return reports.content(id);
    }

    @GetMapping("/api/reports/{id}/pdf")
    public ResponseEntity<byte[]> pdf(@PathVariable Integer id) {
        return file(pdf.render(reports.content(id)), "report-" + id + ".pdf", MediaType.APPLICATION_PDF, true);
    }

    @GetMapping("/api/reports/{id}/docx")
    public ResponseEntity<byte[]> docx(@PathVariable Integer id) {
        return file(docx.render(reports.content(id)), "report-" + id + ".docx", MediaType.parseMediaType(DOCX), false);
    }

    private static ResponseEntity<byte[]> file(byte[] bytes, String name, MediaType type, boolean inline) {
        ContentDisposition cd = (inline ? ContentDisposition.inline() : ContentDisposition.attachment())
                .filename(name, StandardCharsets.UTF_8).build();
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, cd.toString()).contentType(type).body(bytes);
    }

    @PostMapping("/api/reports/{id}/approve")
    public ReportContent approve(@PathVariable Integer id) {
        return reports.approve(id, CurrentUser.require());
    }

    @PostMapping("/api/reports/{id}/work-orders")
    public ResponseEntity<WorkOrderDto> createWorkOrder(@PathVariable Integer id, @RequestBody CreateWorkOrderRequest req) {
        Integer uid = reports.userId(CurrentUser.require());
        return ResponseEntity.status(HttpStatus.CREATED).body(workOrders.create(id, req, uid));
    }

    @GetMapping("/api/reports/{id}/work-orders")
    public List<WorkOrderDto> reportWorkOrders(@PathVariable Integer id) {
        reports.find(id);
        return workOrders.list(null, null, id);
    }

    @GetMapping("/api/work-orders")
    public List<WorkOrderDto> workOrders(@RequestParam(required = false) String status,
                                         @RequestParam(required = false) String equipmentCode) {
        return workOrders.list(status, equipmentCode, null);
    }

    @GetMapping("/api/work-orders/{id}")
    public WorkOrderDto workOrder(@PathVariable Integer id) {
        return workOrders.get(id);
    }

    @PatchMapping("/api/work-orders/{id}")
    public WorkOrderDto patchWorkOrder(@PathVariable Integer id, @RequestBody WorkOrderStatusRequest req) {
        return workOrders.setStatus(id, req == null ? null : req.status(), CurrentUser.require());
    }

    @PutMapping("/api/work-orders/{id}")
    public WorkOrderDto putWorkOrder(@PathVariable Integer id, @RequestBody WorkOrderStatusRequest req) {
        return patchWorkOrder(id, req);
    }
}
