package ru.electroshop.monitoring.processing.entity;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "invalid_reason")
public class InvalidReason {
    @Id
    private Integer id;
    private String code;
    private String name;

    public Integer getId() { return id; }
    public String getCode() { return code; }
    public String getName() { return name; }
}
