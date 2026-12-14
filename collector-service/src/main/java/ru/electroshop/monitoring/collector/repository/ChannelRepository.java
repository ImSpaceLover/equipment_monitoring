package ru.electroshop.monitoring.collector.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.electroshop.monitoring.collector.entity.Channel;

public interface ChannelRepository extends JpaRepository<Channel, Integer> {
}
