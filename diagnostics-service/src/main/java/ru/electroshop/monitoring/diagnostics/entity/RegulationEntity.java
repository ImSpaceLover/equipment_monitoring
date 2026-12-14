package ru.electroshop.monitoring.diagnostics.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDate;

/** Table monitoring.regulations (owned by diagnostics-service). */
@Entity
@Table(name = "regulations")
public class RegulationEntity {
    @Id
    private Integer id;
    private String code;
    private String title;
    private String edition;
    @Column(name = "valid_from")
    private LocalDate validFrom;

    public Integer getId() { return id; }
    public String getCode() { return code; }
    public String getTitle() { return title; }
    public String getEdition() { return edition; }
    public LocalDate getValidFrom() { return validFrom; }
}
