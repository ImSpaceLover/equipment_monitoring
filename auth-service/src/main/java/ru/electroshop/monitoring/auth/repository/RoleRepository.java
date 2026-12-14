package ru.electroshop.monitoring.auth.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.electroshop.monitoring.auth.entity.Role;

import java.util.Optional;

public interface RoleRepository extends JpaRepository<Role, Integer> {
    Optional<Role> findByCode(String code);

    boolean existsByCode(String code);
}
