package ru.electroshop.monitoring.auth.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.electroshop.monitoring.auth.entity.AppUser;

import java.util.Optional;

public interface AppUserRepository extends JpaRepository<AppUser, Integer> {
    Optional<AppUser> findByLogin(String login);

    boolean existsByLogin(String login);
}
