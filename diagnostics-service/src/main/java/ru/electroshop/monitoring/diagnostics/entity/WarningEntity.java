package ru.electroshop.monitoring.diagnostics.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/** Table monitoring.warning (owned by diagnostics-service). */
@Entity
@Table(name = "warning")
public class WarningEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "equipment_id", nullable = false)
    private Integer equipmentId;
    @Column(nullable = false)
    private String source;
    @Column(name = "rule_id")
    private Integer ruleId;
    @Column(name = "ml_model_id")
    private Integer mlModelId;
    @Column(name = "test_norm_id")
    private Integer testNormId;
    @Column(nullable = false)
    private Short level;
    private Double value;
    @Column(name = "raised_at", nullable = false)
    private Instant raisedAt;
    @Column(name = "hold_until")
    private Instant holdUntil;
    @Column(name = "reset_at")
    private Instant resetAt;
    @Column(nullable = false)
    private String status;
    @Column(name = "ack_user_id")
    private Integer ackUserId;
    @Column(name = "ack_at")
    private Instant ackAt;
    /** ML warnings: model hour and version of the ml_evidence row that raised or escalated the warning (V6). */
    @Column(name = "evidence_hour")
    private Instant evidenceHour;
    @Column(name = "evidence_model_version")
    private String evidenceModelVersion;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Integer getEquipmentId() { return equipmentId; }
    public void setEquipmentId(Integer equipmentId) { this.equipmentId = equipmentId; }
    public String getSource() { return source; }
    public void setSource(String source) { this.source = source; }
    public Integer getRuleId() { return ruleId; }
    public void setRuleId(Integer ruleId) { this.ruleId = ruleId; }
    public Integer getMlModelId() { return mlModelId; }
    public void setMlModelId(Integer mlModelId) { this.mlModelId = mlModelId; }
    public Integer getTestNormId() { return testNormId; }
    public void setTestNormId(Integer testNormId) { this.testNormId = testNormId; }
    public Short getLevel() { return level; }
    public void setLevel(Short level) { this.level = level; }
    public Double getValue() { return value; }
    public void setValue(Double value) { this.value = value; }
    public Instant getRaisedAt() { return raisedAt; }
    public void setRaisedAt(Instant raisedAt) { this.raisedAt = raisedAt; }
    public Instant getHoldUntil() { return holdUntil; }
    public void setHoldUntil(Instant holdUntil) { this.holdUntil = holdUntil; }
    public Instant getResetAt() { return resetAt; }
    public void setResetAt(Instant resetAt) { this.resetAt = resetAt; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public Integer getAckUserId() { return ackUserId; }
    public void setAckUserId(Integer ackUserId) { this.ackUserId = ackUserId; }
    public Instant getAckAt() { return ackAt; }
    public void setAckAt(Instant ackAt) { this.ackAt = ackAt; }
    public Instant getEvidenceHour() { return evidenceHour; }
    public void setEvidenceHour(Instant evidenceHour) { this.evidenceHour = evidenceHour; }
    public String getEvidenceModelVersion() { return evidenceModelVersion; }
    public void setEvidenceModelVersion(String evidenceModelVersion) { this.evidenceModelVersion = evidenceModelVersion; }
}
