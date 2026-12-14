package ru.electroshop.monitoring.diagnostics.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.electroshop.monitoring.diagnostics.entity.RuleEntity;

public interface RuleRepository extends JpaRepository<RuleEntity, Integer> {
}
