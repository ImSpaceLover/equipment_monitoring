package ru.electroshop.monitoring.diagnostics.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.electroshop.monitoring.diagnostics.entity.MethodEntity;

public interface MethodRepository extends JpaRepository<MethodEntity, Integer> {
}
