package ru.electroshop.monitoring.diagnostics.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.math.BigDecimal;

/** Table monitoring.rule: warning thresholds by level (owned by diagnostics-service). */
@Entity
@Table(name = "rule")
public class RuleEntity {
    @Id
    private Integer id;
    @Column(name = "type_id", nullable = false)
    private Integer typeId;
    @Column(name = "parameter_id", nullable = false)
    private Integer parameterId;
    @Column(nullable = false)
    private Short level;
    @Column(nullable = false)
    private String comparison;
    @Column(nullable = false)
    private BigDecimal threshold;
    @Column(name = "hold_hours", nullable = false)
    private BigDecimal holdHours;
    @Column(name = "reset_hours", nullable = false)
    private BigDecimal resetHours;
    @Column(name = "regulation_id")
    private Integer regulationId;
    private String clause;

    public Integer getId() { return id; }
    public Integer getTypeId() { return typeId; }
    public Integer getParameterId() { return parameterId; }
    public Short getLevel() { return level; }
    public String getComparison() { return comparison; }
    public BigDecimal getThreshold() { return threshold; }
    public void setThreshold(BigDecimal threshold) { this.threshold = threshold; }
    public BigDecimal getHoldHours() { return holdHours; }
    public void setHoldHours(BigDecimal holdHours) { this.holdHours = holdHours; }
    public BigDecimal getResetHours() { return resetHours; }
    public void setResetHours(BigDecimal resetHours) { this.resetHours = resetHours; }
    public Integer getRegulationId() { return regulationId; }
    public String getClause() { return clause; }
}
