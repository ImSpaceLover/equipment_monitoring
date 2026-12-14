package ru.electroshop.monitoring.tests.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "test_result")
public class TestResult {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "protocol_id", nullable = false)
    private Integer protocolId;
    @Column(name = "equipment_parameter_id", nullable = false)
    private Integer equipmentParameterId;
    @Column(name = "value_num")
    private Double valueNum;
    @Column(name = "value_text")
    private String valueText;
    @Column(nullable = false)
    private String validity = "valid";
    @Column(name = "reason_id")
    private Integer reasonId;

    public Long getId() { return id; }
    public Integer getProtocolId() { return protocolId; }
    public void setProtocolId(Integer protocolId) { this.protocolId = protocolId; }
    public Integer getEquipmentParameterId() { return equipmentParameterId; }
    public void setEquipmentParameterId(Integer v) { this.equipmentParameterId = v; }
    public Double getValueNum() { return valueNum; }
    public void setValueNum(Double valueNum) { this.valueNum = valueNum; }
    public String getValueText() { return valueText; }
    public void setValueText(String valueText) { this.valueText = valueText; }
    public String getValidity() { return validity; }
    public void setValidity(String validity) { this.validity = validity; }
    public Integer getReasonId() { return reasonId; }
    public void setReasonId(Integer reasonId) { this.reasonId = reasonId; }
}
