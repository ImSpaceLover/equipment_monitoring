package ru.electroshop.monitoring.collector.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.electroshop.monitoring.collector.entity.EquipmentParameter;

import java.util.List;
import java.util.Optional;

public interface EquipmentParameterRepository extends JpaRepository<EquipmentParameter, Integer> {
    Optional<EquipmentParameter> findByEquipmentIdAndParameterId(Integer equipmentId, Integer parameterId);

    List<EquipmentParameter> findByEquipmentId(Integer equipmentId);
}
