package ru.electroshop.monitoring.tests.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.electroshop.monitoring.tests.entity.EquipmentTestType;

import java.util.Optional;

public interface EquipmentTestTypeRepository extends JpaRepository<EquipmentTestType, Integer> {
    Optional<EquipmentTestType> findByEquipmentIdAndTestTypeId(Integer equipmentId, Integer testTypeId);
}
