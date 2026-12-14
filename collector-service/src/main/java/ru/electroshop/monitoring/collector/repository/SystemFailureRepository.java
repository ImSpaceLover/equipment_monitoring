package ru.electroshop.monitoring.collector.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;
import ru.electroshop.monitoring.collector.entity.SystemFailure;

import java.time.Instant;
import java.util.List;

public interface SystemFailureRepository extends JpaRepository<SystemFailure, Long> {

    List<SystemFailure> findByStatusAndKindIn(String status, List<String> kinds);

    List<SystemFailure> findByStatusAndKindAndDescriptionStartingWith(String status, String kind, String prefix);

    /** Data came back: an open failure becomes resolved; a failure already closed by the operator keeps its status. */
    @Modifying
    @Transactional
    @Query("update SystemFailure f set f.resolvedAt = coalesce(f.resolvedAt, :at),"
            + " f.status = case when f.status = 'open' then 'resolved' else f.status end where f.id = :id")
    int resolve(Long id, Instant at);
}
