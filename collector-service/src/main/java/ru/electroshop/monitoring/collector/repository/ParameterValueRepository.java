package ru.electroshop.monitoring.collector.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.electroshop.monitoring.collector.entity.ParameterValue;

import java.util.List;

public interface ParameterValueRepository extends JpaRepository<ParameterValue, Long> {
    List<ParameterValue> findByEquipmentParameterIdAndValidToIsNull(Integer equipmentParameterId);
}
