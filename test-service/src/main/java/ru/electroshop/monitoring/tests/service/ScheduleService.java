package ru.electroshop.monitoring.tests.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.electroshop.monitoring.common.messages.NotificationMessage;
import ru.electroshop.monitoring.common.model.NotificationKind;
import ru.electroshop.monitoring.tests.config.ApiException;
import ru.electroshop.monitoring.tests.dto.Dtos.NextDateRequest;
import ru.electroshop.monitoring.tests.dto.Dtos.ScheduleItemDto;
import ru.electroshop.monitoring.tests.entity.EquipmentTestType;
import ru.electroshop.monitoring.tests.repository.EquipmentTestTypeRepository;
import ru.electroshop.monitoring.tests.repository.KafkaEvents;
import ru.electroshop.monitoring.tests.repository.ReferenceDao;
import ru.electroshop.monitoring.tests.repository.ReferenceDao.ScheduleRow;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Test schedule (equipment_test_type): reminders DUE_SOON / OVERDUE to topic notifications.
 * Tick every minute: in demo mode (DEMO_MODE=true) every tick checks; otherwise the check runs once after startup
 * and then once a day after 06:00 (server local time). One item+kind is re-published at most every
 * demo-republish-minutes (demo) or once per day (normal).
 */
@Service
public class ScheduleService {
    private static final Logger log = LoggerFactory.getLogger(ScheduleService.class);

    private final ReferenceDao ref;
    private final EquipmentTestTypeRepository schedule;
    private final KafkaEvents events;
    private final Audit audit;
    private final boolean demo;
    private final int dueSoonDays;
    private final int dailyHour;
    private final Duration republish;
    private final Map<String, Instant> lastPublished = new ConcurrentHashMap<>();
    private volatile LocalDate lastDailyRun;

    public ScheduleService(ReferenceDao ref, EquipmentTestTypeRepository schedule, KafkaEvents events, Audit audit,
                           @Value("${tests.demo-mode:false}") boolean demo,
                           @Value("${tests.schedule.due-soon-days:14}") int dueSoonDays,
                           @Value("${tests.schedule.daily-hour:6}") int dailyHour,
                           @Value("${tests.schedule.demo-republish-minutes:10}") int republishMinutes) {
        this.ref = ref;
        this.schedule = schedule;
        this.events = events;
        this.audit = audit;
        this.demo = demo;
        this.dueSoonDays = dueSoonDays;
        this.dailyHour = dailyHour;
        this.republish = demo ? Duration.ofMinutes(republishMinutes) : Duration.ofHours(20);
    }

    public List<ScheduleItemDto> list(String equipmentCode, String status) {
        LocalDate today = LocalDate.now();
        return ref.schedule().stream()
                .filter(r -> equipmentCode == null || equipmentCode.isBlank() || equipmentCode.equals(r.equipmentCode()))
                .filter(r -> status == null || status.isBlank() || status.equals(r.status()))
                .map(r -> r.toDto(today)).toList();
    }

    @Scheduled(initialDelayString = "${tests.schedule.initial-delay-ms:15000}", fixedDelayString = "${tests.schedule.tick-ms:60000}")
    public void tick() {
        LocalDateTime now = LocalDateTime.now();
        boolean run = demo || lastDailyRun == null
                || (!now.toLocalDate().equals(lastDailyRun) && now.getHour() >= dailyHour);
        if (!run) {
            return;
        }
        lastDailyRun = now.toLocalDate();
        try {
            int n = check(now.toLocalDate(), Instant.now());
            log.info("Schedule check: {} notification(s) published", n);
        } catch (Exception e) {
            log.warn("Schedule check failed: {}", e.getMessage());
        }
    }

    /** One check of the whole schedule. @return number of published notifications */
    @Transactional
    public int check(LocalDate today, Instant now) {
        int published = 0;
        for (ScheduleRow r : ref.schedule()) {
            Optional<NotificationKind> kind = ScheduleRules.notification(r.nextDate(), today, dueSoonDays);
            if (kind.isEmpty()) {
                continue;
            }
            String newStatus = kind.get() == NotificationKind.OVERDUE ? ScheduleRules.OVERDUE : ScheduleRules.DUE;
            if (!newStatus.equals(r.status())) {
                ref.updateScheduleStatus(r.id(), newStatus);
            }
            if (shouldPublish(r.id(), kind.get(), now)) {
                events.publishNotification(new NotificationMessage(now, r.equipmentCode(), r.testTypeCode(),
                        r.nextDate(), kind.get().name()));
                published++;
            }
        }
        return published;
    }

    /** Throttle: the same item and kind at most once per republish interval. */
    boolean shouldPublish(Integer itemId, NotificationKind kind, Instant now) {
        String key = itemId + ":" + kind;
        Instant last = lastPublished.get(key);
        if (last != null && Duration.between(last, now).compareTo(republish) < 0) {
            return false;
        }
        lastPublished.put(key, now);
        return true;
    }

    /** From report-service (work order extra_test): move next_date. */
    @Transactional
    public ScheduleItemDto setNextDate(Integer id, NextDateRequest req) {
        if (req == null || req.nextDate() == null) {
            throw ApiException.badRequest("nextDate обязателен");
        }
        EquipmentTestType ett = schedule.findById(id)
                .orElseThrow(() -> ApiException.notFound("строка графика " + id + " не найдена"));
        LocalDate old = ett.getNextDate();
        LocalDate today = LocalDate.now();
        ett.setNextDate(req.nextDate());
        ett.setStatus(ScheduleRules.status(req.nextDate(), today, dueSoonDays));
        schedule.saveAndFlush(ett);
        lastPublished.keySet().removeIf(k -> k.startsWith(id + ":"));
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("oldNextDate", String.valueOf(old));
        details.put("nextDate", req.nextDate().toString());
        details.put("workOrderId", req.workOrderId());
        audit.system("system", "SCHEDULE_NEXT_DATE", "equipment_test_type", id, details);
        return ref.scheduleRow(id).orElseThrow().toDto(today);
    }
}
