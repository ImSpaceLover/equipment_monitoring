package ru.electroshop.monitoring.processing.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.electroshop.monitoring.processing.entity.Event;

public interface EventRepository extends JpaRepository<Event, Long> {
}
