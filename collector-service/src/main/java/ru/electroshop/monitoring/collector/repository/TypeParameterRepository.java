package ru.electroshop.monitoring.collector.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.electroshop.monitoring.collector.entity.TypeParameter;

import java.util.List;

public interface TypeParameterRepository extends JpaRepository<TypeParameter, TypeParameter.Key> {
    List<TypeParameter> findByTypeId(Integer typeId);
}
