package ru.electroshop.monitoring.collector.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.electroshop.monitoring.collector.entity.AsutpConnection;

import java.util.List;

public interface AsutpConnectionRepository extends JpaRepository<AsutpConnection, Integer> {
    List<AsutpConnection> findByIsActiveTrueOrderById();
}
