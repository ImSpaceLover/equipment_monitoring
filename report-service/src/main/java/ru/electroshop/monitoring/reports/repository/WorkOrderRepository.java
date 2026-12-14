package ru.electroshop.monitoring.reports.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.electroshop.monitoring.reports.entity.WorkOrder;

public interface WorkOrderRepository extends JpaRepository<WorkOrder, Integer> {
}
