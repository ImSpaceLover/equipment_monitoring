package ru.electroshop.monitoring.reports.dto;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** REST DTOs of report-service. */
public final class ReportDtos {
    private ReportDtos() {
    }

    /**
     * Body of POST /api/reports. equipment empty or null = all. If lastModelDay = true or both dates are omitted:
     * model-time sections use the latest model day present in calc_value, wall-time sections use today.
     */
    public record CreateReportRequest(LocalDate periodFrom, LocalDate periodTo, List<String> equipment,
                                      Boolean lastModelDay) {
    }

    public record UserRef(Integer id, String login, String fullName) {
    }

    public record SummaryRow(String equipmentCode, String equipmentName, Double maxThetaH, Instant maxThetaHAt,
                             Double wearMin, Double lStart, Double lEnd, Double remainingLifeH,
                             Double remainingLifePct, int warningCount, int maxWarningLevel, int eventCount,
                             int failureCount) {
    }

    /** parameterCode: rule parameter (THETA_H, TOP_OIL, ML_RESIDUAL_LEVEL, REMAINING_LIFE_PCT). */
    public record WarningRow(Long id, String equipmentCode, Instant raisedAt, int level, String source,
                             String parameterCode, String parameterName, Double value, Double setpoint,
                             String comparison, String status, Instant ackAt, Instant resetAt) {
    }

    public record FailureRow(Long id, String kind, String equipmentCode, Integer channelId, String description,
                             Instant detectedAt, Instant resolvedAt, String status) {
    }

    public record ProtocolRow(Integer id, String number, int revision, String equipmentCode, String testTypeCode,
                              String testTypeName, LocalDate testDate, String status) {
    }

    public record EventRow(Long id, String equipmentCode, String typeCode, String typeName, Instant ts, Double value) {
    }

    public record ScheduleRow(Integer equipmentTestTypeId, String equipmentCode, String testTypeCode,
                              String testTypeName, LocalDate nextDate, String status) {
    }

    /** kind: EXTRA_TEST, COOLING_CHECK, OVERDUE_TESTS, NONE. */
    public record Recommendation(String equipmentCode, String kind, String text, String reason) {
    }

    public record WorkOrderDto(Integer id, Integer reportId, String equipmentCode, String equipmentName, String kind,
                               Integer equipmentTestTypeId, String testTypeCode, String testTypeName, String text,
                               LocalDate dueDate, String status, UserRef createdBy, Instant createdAt) {
    }

    /** Time bases of the sections (DESIGN section 4). */
    public record TimeBase(String section, String base, LocalDate from, LocalDate to) {
    }

    /**
     * Full report (GET /api/reports/{id}). The computed part is a snapshot taken at creation; status, approval and
     * work orders are current values.
     */
    public record ReportContent(Integer id, String status, int revision, LocalDate periodFrom, LocalDate periodTo,
                                LocalDate modelPeriodFrom, LocalDate modelPeriodTo, boolean lastModelDay,
                                List<TimeBase> timeBases, Instant generatedAt, List<String> equipment,
                                List<SummaryRow> summary, List<WarningRow> warnings, List<FailureRow> failures,
                                List<ProtocolRow> protocols, List<EventRow> events, List<ScheduleRow> overdueTests,
                                List<Recommendation> recommendations, List<WorkOrderDto> workOrders,
                                UserRef createdBy, Instant createdAt, UserRef approvedBy, Instant approvedAt) {
        public ReportContent withState(String status, UserRef approvedBy, Instant approvedAt, List<WorkOrderDto> wo,
                                       UserRef createdBy, Instant createdAt) {
            return new ReportContent(id, status, revision, periodFrom, periodTo, modelPeriodFrom, modelPeriodTo,
                    lastModelDay, timeBases, generatedAt, equipment, summary, warnings, failures, protocols, events,
                    overdueTests, recommendations, wo, createdBy, createdAt, approvedBy, approvedAt);
        }
    }

    public record ReportSummaryDto(Integer id, LocalDate periodFrom, LocalDate periodTo, String status, int revision,
                                   List<String> equipment, UserRef createdBy, Instant createdAt, UserRef approvedBy,
                                   Instant approvedAt, int workOrderCount) {
    }

    /** Body of POST /api/reports/{id}/work-orders. */
    public record CreateWorkOrderRequest(String equipmentCode, String kind, Integer equipmentTestTypeId,
                                         String testTypeCode, String text, LocalDate dueDate) {
    }

    /** Body of PATCH/PUT /api/work-orders/{id}. */
    public record WorkOrderStatusRequest(String status) {
    }
}
