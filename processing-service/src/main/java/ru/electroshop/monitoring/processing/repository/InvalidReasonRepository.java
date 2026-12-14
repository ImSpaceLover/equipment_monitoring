package ru.electroshop.monitoring.processing.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.electroshop.monitoring.processing.entity.InvalidReason;

public interface InvalidReasonRepository extends JpaRepository<InvalidReason, Integer> {
}
