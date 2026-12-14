package ru.electroshop.monitoring.diagnostics.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** Table monitoring.method (owned by diagnostics-service). */
@Entity
@Table(name = "method")
public class MethodEntity {
    @Id
    private Integer id;
    private String code;
    private String name;
    @Column(name = "regulation_id")
    private Integer regulationId;
    private String clause;
    private String version;

    public Integer getId() { return id; }
    public String getCode() { return code; }
    public String getName() { return name; }
    public Integer getRegulationId() { return regulationId; }
    public String getClause() { return clause; }
    public String getVersion() { return version; }
}
