package ru.electroshop.monitoring.collector.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;
import ru.electroshop.monitoring.collector.entity.CommSession;

import java.time.Instant;

public interface CommSessionRepository extends JpaRepository<CommSession, Long> {

    /** Closes sessions left open by a previous run of the collector. */
    @Modifying
    @Transactional
    @Query("update CommSession s set s.disconnectedAt = coalesce(s.lastPacketAt, s.connectedAt) where s.disconnectedAt is null")
    int closeDangling();

    @Modifying
    @Transactional
    @Query("update CommSession s set s.lastPacketAt = :last, s.packetsReceived = :packets where s.id = :id")
    int updateCounters(Long id, Instant last, long packets);

    @Modifying
    @Transactional
    @Query("update CommSession s set s.lastPacketAt = coalesce(:last, s.lastPacketAt), s.packetsReceived = :packets,"
            + " s.disconnectedAt = :at where s.id = :id")
    int close(Long id, Instant last, long packets, Instant at);
}
