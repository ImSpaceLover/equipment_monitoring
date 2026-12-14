package ru.electroshop.monitoring.processing.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.electroshop.monitoring.processing.entity.ValidityRule;

public interface ValidityRuleRepository extends JpaRepository<ValidityRule, Integer> {
}
