package ru.electroshop.monitoring.collector.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.electroshop.monitoring.collector.entity.Parameter;

import java.util.Optional;

public interface ParameterRepository extends JpaRepository<Parameter, Integer> {
    Optional<Parameter> findByCode(String code);

    boolean existsByCode(String code);
}
