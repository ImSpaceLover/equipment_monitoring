package ru.electroshop.monitoring.collector.entity;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDate;

/** status: in_service | reserve | repair | decommissioned. */
@Entity
@Table(name = "equipment")
public class Equipment {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Integer id;
    private Integer typeId;
    private Integer parentId;
    private String code;
    private String name;
    private String location;
    private LocalDate commissionedAt;
    private String status;

    public Integer getId() { return id; }
    public Integer getTypeId() { return typeId; }
    public void setTypeId(Integer typeId) { this.typeId = typeId; }
    public Integer getParentId() { return parentId; }
    public void setParentId(Integer parentId) { this.parentId = parentId; }
    public String getCode() { return code; }
    public void setCode(String code) { this.code = code; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getLocation() { return location; }
    public void setLocation(String location) { this.location = location; }
    public LocalDate getCommissionedAt() { return commissionedAt; }
    public void setCommissionedAt(LocalDate commissionedAt) { this.commissionedAt = commissionedAt; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
}
