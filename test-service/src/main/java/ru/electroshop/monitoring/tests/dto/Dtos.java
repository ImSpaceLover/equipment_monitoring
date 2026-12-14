package ru.electroshop.monitoring.tests.dto;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** REST DTOs of test-service (JSON keys = record component names). */
public final class Dtos {
    private Dtos() {
    }

    // ---------- reference data ----------

    public record EquipmentDto(Integer id, String code, String name, String typeCode, String location, String status) {
    }

    public record InstrumentDto(Integer id, String name, String serialNo, LocalDate verifiedUntil,
                                boolean verificationExpired) {
    }

    public record NormDto(String equipmentTypeCode, Double min, Double max, String regulationCode, String clause) {
    }

    /** A result parameter of a test type: norms (informative) and admissible range of units (validity_rule). */
    public record ResultParamDto(String parameterCode, String name, String unit, Double normMin, Double normMax,
                                 List<NormDto> norms, Double unitMin, Double unitMax) {
    }

    /** A condition parameter of a test type with its allowed range (test_condition). */
    public record ConditionParamDto(String parameterCode, String name, String unit, Double min, Double max,
                                    String regulationCode, String clause) {
    }

    public record TestTypeDto(Integer id, String code, String name, String laboratory, boolean requiresSample,
                              String regulationCode, String regulationTitle, String clause,
                              List<ResultParamDto> results, List<ConditionParamDto> conditions) {
    }

    public record ScheduleItemDto(Integer id, Integer equipmentId, String equipmentCode, String equipmentName,
                                  Integer testTypeId, String testTypeCode, String testTypeName, String laboratory,
                                  int periodMonths, LocalDate lastDate, LocalDate nextDate, String status,
                                  Long daysLeft) {
    }

    // ---------- requests ----------

    public record ValueInput(String parameterCode, Double value) {
    }

    public record SampleInput(String sampleNo, Instant takenAt, List<ValueInput> conditions, String note) {
    }

    /**
     * Body of POST /api/tests/protocols and POST /api/tests/protocols/{id}/revise.
     * Either equipmentTestTypeId or equipmentCode + testTypeCode (ignored for revise).
     */
    public record CreateProtocolRequest(Integer equipmentTestTypeId, String equipmentCode, String testTypeCode,
                                        LocalDate testDate, Integer instrumentId, SampleInput sample,
                                        List<ValueInput> results, List<ValueInput> conditions) {
    }

    public record Remark(String parameterCode, String reasonCode, String message) {
    }

    public record Note(String parameterCode, String message) {
    }

    /** Body of POST /internal/protocols/{id}/validation (from processing-service). */
    public record ValidationRequest(boolean ok, List<Remark> remarks, List<Note> notes) {
    }

    /** Body of POST /internal/schedule/{equipmentTestTypeId}/next-date (from report-service). */
    public record NextDateRequest(LocalDate nextDate, Integer workOrderId) {
    }

    // ---------- protocols ----------

    public record UserRef(Integer id, String login, String fullName) {
    }

    public record RevisionRef(Integer id, int revision, String status, LocalDate testDate, Instant createdAt) {
    }

    public record ResultRow(String parameterCode, String name, String unit, Double value, String validity,
                            String reasonCode, String reasonName, Double normMin, Double normMax, Boolean inNorm) {
    }

    public record ConditionRow(String parameterCode, String name, String unit, Double value, Double min, Double max,
                               Boolean ok) {
    }

    public record SampleDto(Integer id, String sampleNo, Instant takenAt, UserRef takenBy, String note,
                            List<ConditionRow> conditions) {
    }

    /** validationState: pending (no answer of processing yet), ok, remarks. */
    public record ProtocolSummaryDto(Integer id, String number, int revision, Integer previousId,
                                     Integer equipmentTestTypeId, String equipmentCode, String equipmentName,
                                     String testTypeCode, String testTypeName, LocalDate testDate, String status,
                                     String validationState, UserRef createdBy, Instant createdAt,
                                     UserRef approvedBy, Instant approvedAt) {
    }

    public record ProtocolDetailDto(Integer id, String number, int revision, Integer previousId,
                                    Integer nextRevisionId, Integer equipmentTestTypeId, String equipmentCode,
                                    String equipmentName, String testTypeCode, String testTypeName,
                                    String laboratory, String regulationCode, String regulationTitle, String clause,
                                    LocalDate testDate, String status, String validationState,
                                    InstrumentDto instrument, SampleDto sample,
                                    List<ResultRow> results, List<ConditionRow> conditions,
                                    List<Remark> remarks, List<Note> notes, List<RevisionRef> revisions,
                                    UserRef createdBy, Instant createdAt, UserRef approvedBy, Instant approvedAt) {
    }
}
