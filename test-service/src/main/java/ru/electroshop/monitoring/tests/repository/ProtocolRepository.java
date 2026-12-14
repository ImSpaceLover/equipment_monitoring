package ru.electroshop.monitoring.tests.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import ru.electroshop.monitoring.tests.entity.Protocol;

import java.util.List;
import java.util.Optional;

public interface ProtocolRepository extends JpaRepository<Protocol, Integer> {
    List<Protocol> findByNumberOrderByRevisionAsc(String number);

    Optional<Protocol> findFirstByPreviousId(Integer previousId);

    @Query("select count(distinct p.number) from Protocol p where p.number like ?1")
    long countNumbersLike(String pattern);

}
