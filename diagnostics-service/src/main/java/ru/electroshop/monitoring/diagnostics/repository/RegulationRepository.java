package ru.electroshop.monitoring.diagnostics.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.electroshop.monitoring.diagnostics.entity.RegulationEntity;

public interface RegulationRepository extends JpaRepository<RegulationEntity, Integer> {
}
