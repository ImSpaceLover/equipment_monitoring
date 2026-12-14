package ru.electroshop.monitoring.collector.entity;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "asutp_connection")
public class AsutpConnection {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Integer id;
    private String name;
    private String protocol;
    private String address;
    @jakarta.persistence.Column(name = "poll_period_s")
    private Integer pollPeriodS;
    private Boolean isActive;

    public Integer getId() { return id; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getProtocol() { return protocol; }
    public void setProtocol(String protocol) { this.protocol = protocol; }
    public String getAddress() { return address; }
    public void setAddress(String address) { this.address = address; }
    public Integer getPollPeriodS() { return pollPeriodS; }
    public void setPollPeriodS(Integer pollPeriodS) { this.pollPeriodS = pollPeriodS; }
    public Boolean getIsActive() { return isActive; }
    public void setIsActive(Boolean active) { isActive = active; }
}
