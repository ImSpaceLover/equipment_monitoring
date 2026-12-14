package ru.electroshop.monitoring.tests.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.electroshop.monitoring.tests.entity.TestResult;

import java.util.List;

public interface TestResultRepository extends JpaRepository<TestResult, Long> {
    List<TestResult> findByProtocolIdOrderByIdAsc(Integer protocolId);
}
