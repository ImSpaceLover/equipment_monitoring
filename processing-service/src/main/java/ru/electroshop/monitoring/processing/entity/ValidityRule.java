package ru.electroshop.monitoring.processing.entity;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.math.BigDecimal;

@Entity
@Table(name = "validity_rule")
public class ValidityRule {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Integer id;
    private Integer typeId;
    private Integer parameterId;
    private BigDecimal minValue;
    private BigDecimal maxValue;
    private BigDecimal maxRatePerMin;
    private BigDecimal stuckHours;
    private Integer regulationId;
    private String clause;

    public Integer getId() { return id; }
    public Integer getTypeId() { return typeId; }
    public Integer getParameterId() { return parameterId; }
    public BigDecimal getMinValue() { return minValue; }
    public void setMinValue(BigDecimal minValue) { this.minValue = minValue; }
    public BigDecimal getMaxValue() { return maxValue; }
    public void setMaxValue(BigDecimal maxValue) { this.maxValue = maxValue; }
    public BigDecimal getMaxRatePerMin() { return maxRatePerMin; }
    public void setMaxRatePerMin(BigDecimal maxRatePerMin) { this.maxRatePerMin = maxRatePerMin; }
    public BigDecimal getStuckHours() { return stuckHours; }
    public void setStuckHours(BigDecimal stuckHours) { this.stuckHours = stuckHours; }
    public Integer getRegulationId() { return regulationId; }
    public String getClause() { return clause; }
}
