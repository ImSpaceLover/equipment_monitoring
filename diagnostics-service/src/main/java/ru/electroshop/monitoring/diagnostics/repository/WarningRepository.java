package ru.electroshop.monitoring.diagnostics.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.electroshop.monitoring.diagnostics.entity.WarningEntity;

import java.util.Collection;
import java.util.List;

public interface WarningRepository extends JpaRepository<WarningEntity, Long> {
    List<WarningEntity> findByStatusInOrderByIdAsc(Collection<String> statuses);
}
