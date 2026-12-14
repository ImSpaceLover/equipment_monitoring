package ru.electroshop.monitoring.collector.entity;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.Instant;

/** source: passport | protocol | manual. The current value has valid_to = null. */
@Entity
@Table(name = "parameter_value")
public class ParameterValue {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    private Integer equipmentParameterId;
    private BigDecimal valueNum;
    private String valueText;
    private Instant validFrom;
    private Instant validTo;
    private String source;

    public Long getId() { return id; }
    public Integer getEquipmentParameterId() { return equipmentParameterId; }
    public void setEquipmentParameterId(Integer equipmentParameterId) { this.equipmentParameterId = equipmentParameterId; }
    public BigDecimal getValueNum() { return valueNum; }
    public void setValueNum(BigDecimal valueNum) { this.valueNum = valueNum; }
    public String getValueText() { return valueText; }
    public void setValueText(String valueText) { this.valueText = valueText; }
    public Instant getValidFrom() { return validFrom; }
    public void setValidFrom(Instant validFrom) { this.validFrom = validFrom; }
    public Instant getValidTo() { return validTo; }
    public void setValidTo(Instant validTo) { this.validTo = validTo; }
    public String getSource() { return source; }
    public void setSource(String source) { this.source = source; }
}
