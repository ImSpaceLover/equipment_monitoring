package ru.electroshop.monitoring.tests.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.time.LocalDate;

@Entity
@Table(name = "protocol")
public class Protocol {
    public static final String DRAFT = "draft";
    public static final String NEEDS_FIX = "needs_fix";
    public static final String APPROVED = "approved";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Integer id;
    @Column(name = "equipment_test_type_id", nullable = false)
    private Integer equipmentTestTypeId;
    @Column(name = "sample_id")
    private Integer sampleId;
    @Column(name = "instrument_id")
    private Integer instrumentId;
    @Column(nullable = false)
    private String number;
    @Column(nullable = false)
    private int revision = 1;
    @Column(name = "previous_id")
    private Integer previousId;
    @Column(name = "test_date", nullable = false)
    private LocalDate testDate;
    @Column(nullable = false)
    private String status = DRAFT;
    @Column(name = "created_by", nullable = false)
    private Integer createdBy;
    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
    @Column(name = "approved_by")
    private Integer approvedBy;
    @Column(name = "approved_at")
    private Instant approvedAt;

    public Integer getId() { return id; }
    public void setId(Integer id) { this.id = id; }
    public Integer getEquipmentTestTypeId() { return equipmentTestTypeId; }
    public void setEquipmentTestTypeId(Integer v) { this.equipmentTestTypeId = v; }
    public Integer getSampleId() { return sampleId; }
    public void setSampleId(Integer sampleId) { this.sampleId = sampleId; }
    public Integer getInstrumentId() { return instrumentId; }
    public void setInstrumentId(Integer instrumentId) { this.instrumentId = instrumentId; }
    public String getNumber() { return number; }
    public void setNumber(String number) { this.number = number; }
    public int getRevision() { return revision; }
    public void setRevision(int revision) { this.revision = revision; }
    public Integer getPreviousId() { return previousId; }
    public void setPreviousId(Integer previousId) { this.previousId = previousId; }
    public LocalDate getTestDate() { return testDate; }
    public void setTestDate(LocalDate testDate) { this.testDate = testDate; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public Integer getCreatedBy() { return createdBy; }
    public void setCreatedBy(Integer createdBy) { this.createdBy = createdBy; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Integer getApprovedBy() { return approvedBy; }
    public void setApprovedBy(Integer approvedBy) { this.approvedBy = approvedBy; }
    public Instant getApprovedAt() { return approvedAt; }
    public void setApprovedAt(Instant approvedAt) { this.approvedAt = approvedAt; }
}
