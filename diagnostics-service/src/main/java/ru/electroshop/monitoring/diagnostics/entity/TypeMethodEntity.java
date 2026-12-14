package ru.electroshop.monitoring.diagnostics.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;

import java.io.Serializable;
import java.util.Objects;

/** Table monitoring.type_method: methods applied to an equipment type (owned by diagnostics-service). */
@Entity
@Table(name = "type_method")
@IdClass(TypeMethodEntity.Key.class)
public class TypeMethodEntity {
    @Id
    @Column(name = "type_id")
    private Integer typeId;
    @Id
    @Column(name = "method_id")
    private Integer methodId;
    @Column(name = "is_active")
    private Boolean active;

    public Integer getTypeId() { return typeId; }
    public Integer getMethodId() { return methodId; }
    public Boolean getActive() { return active; }

    public static class Key implements Serializable {
        private Integer typeId;
        private Integer methodId;

        public Key() {
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Key k && Objects.equals(typeId, k.typeId) && Objects.equals(methodId, k.methodId);
        }

        @Override
        public int hashCode() {
            return Objects.hash(typeId, methodId);
        }
    }
}
