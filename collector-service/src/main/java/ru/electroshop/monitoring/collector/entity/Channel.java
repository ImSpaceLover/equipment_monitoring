package ru.electroshop.monitoring.collector.entity;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.math.BigDecimal;

@Entity
@Table(name = "channel")
public class Channel {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Integer id;
    private Integer connectionId;
    private Integer equipmentParameterId;
    private String signalAddress;
    private BigDecimal scale;
    private BigDecimal offsetValue;
    @jakarta.persistence.Column(name = "max_delay_s")
    private Integer maxDelayS;

    public Integer getId() { return id; }
    public Integer getConnectionId() { return connectionId; }
    public void setConnectionId(Integer connectionId) { this.connectionId = connectionId; }
    public Integer getEquipmentParameterId() { return equipmentParameterId; }
    public void setEquipmentParameterId(Integer equipmentParameterId) { this.equipmentParameterId = equipmentParameterId; }
    public String getSignalAddress() { return signalAddress; }
    public void setSignalAddress(String signalAddress) { this.signalAddress = signalAddress; }
    public BigDecimal getScale() { return scale; }
    public void setScale(BigDecimal scale) { this.scale = scale; }
    public BigDecimal getOffsetValue() { return offsetValue; }
    public void setOffsetValue(BigDecimal offsetValue) { this.offsetValue = offsetValue; }
    public Integer getMaxDelayS() { return maxDelayS; }
    public void setMaxDelayS(Integer maxDelayS) { this.maxDelayS = maxDelayS; }
}
