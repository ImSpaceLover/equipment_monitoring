package ru.electroshop.monitoring.collector.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.electroshop.monitoring.collector.entity.EquipmentType;

import java.util.Optional;

public interface EquipmentTypeRepository extends JpaRepository<EquipmentType, Integer> {
    Optional<EquipmentType> findByCode(String code);
}
