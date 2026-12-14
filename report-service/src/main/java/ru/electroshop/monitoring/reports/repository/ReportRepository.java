package ru.electroshop.monitoring.reports.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.electroshop.monitoring.reports.entity.Report;

public interface ReportRepository extends JpaRepository<Report, Integer> {
}
