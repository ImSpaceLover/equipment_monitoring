package ru.electroshop.monitoring.reports.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.time.LocalDate;

@Entity
@Table(name = "work_order")
public class WorkOrder {
    public static final String MAINTENANCE = "maintenance";
    public static final String EXTRA_TEST = "extra_test";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Integer id;
    @Column(name = "report_id")
    private Integer reportId;
    @Column(name = "equipment_id", nullable = false)
    private Integer equipmentId;
    @Column(nullable = false)
    private String kind;
    @Column(name = "equipment_test_type_id")
    private Integer equipmentTestTypeId;
    @Column(nullable = false)
    private String text;
    @Column(name = "due_date")
    private LocalDate dueDate;
    @Column(nullable = false)
    private String status = "issued";
    @Column(name = "created_by", nullable = false)
    private Integer createdBy;
    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    public Integer getId() { return id; }
    public Integer getReportId() { return reportId; }
    public void setReportId(Integer reportId) { this.reportId = reportId; }
    public Integer getEquipmentId() { return equipmentId; }
    public void setEquipmentId(Integer equipmentId) { this.equipmentId = equipmentId; }
    public String getKind() { return kind; }
    public void setKind(String kind) { this.kind = kind; }
    public Integer getEquipmentTestTypeId() { return equipmentTestTypeId; }
    public void setEquipmentTestTypeId(Integer v) { this.equipmentTestTypeId = v; }
    public String getText() { return text; }
    public void setText(String text) { this.text = text; }
    public LocalDate getDueDate() { return dueDate; }
    public void setDueDate(LocalDate dueDate) { this.dueDate = dueDate; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public Integer getCreatedBy() { return createdBy; }
    public void setCreatedBy(Integer createdBy) { this.createdBy = createdBy; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}
