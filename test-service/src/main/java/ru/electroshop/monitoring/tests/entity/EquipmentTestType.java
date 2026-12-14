package ru.electroshop.monitoring.tests.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDate;

/** Schedule row: equipment - test type, period and dates. */
@Entity
@Table(name = "equipment_test_type")
public class EquipmentTestType {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Integer id;
    @Column(name = "equipment_id", nullable = false)
    private Integer equipmentId;
    @Column(name = "test_type_id", nullable = false)
    private Integer testTypeId;
    @Column(name = "period_months", nullable = false)
    private int periodMonths;
    @Column(name = "last_date")
    private LocalDate lastDate;
    @Column(name = "next_date")
    private LocalDate nextDate;
    @Column(nullable = false)
    private String status;

    public Integer getId() { return id; }
    public Integer getEquipmentId() { return equipmentId; }
    public void setEquipmentId(Integer equipmentId) { this.equipmentId = equipmentId; }
    public Integer getTestTypeId() { return testTypeId; }
    public void setTestTypeId(Integer testTypeId) { this.testTypeId = testTypeId; }
    public int getPeriodMonths() { return periodMonths; }
    public void setPeriodMonths(int periodMonths) { this.periodMonths = periodMonths; }
    public LocalDate getLastDate() { return lastDate; }
    public void setLastDate(LocalDate lastDate) { this.lastDate = lastDate; }
    public LocalDate getNextDate() { return nextDate; }
    public void setNextDate(LocalDate nextDate) { this.nextDate = nextDate; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
}
