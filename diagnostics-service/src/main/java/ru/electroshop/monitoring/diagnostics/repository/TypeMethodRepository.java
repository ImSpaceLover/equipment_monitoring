package ru.electroshop.monitoring.diagnostics.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.electroshop.monitoring.diagnostics.entity.TypeMethodEntity;

public interface TypeMethodRepository extends JpaRepository<TypeMethodEntity, TypeMethodEntity.Key> {
}
