package ru.electroshop.monitoring.tests.service;

import org.junit.jupiter.api.Test;
import ru.electroshop.monitoring.common.model.NotificationKind;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScheduleRulesTest {
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 14);

    @Test
    void dueSoonWithin14Days() {
        assertEquals(Optional.of(NotificationKind.DUE_SOON), ScheduleRules.notification(TODAY.plusDays(7), TODAY, 14));
        assertEquals(Optional.of(NotificationKind.DUE_SOON), ScheduleRules.notification(TODAY.plusDays(14), TODAY, 14));
        assertEquals(Optional.of(NotificationKind.DUE_SOON), ScheduleRules.notification(TODAY, TODAY, 14));
        assertEquals("due", ScheduleRules.status(TODAY.plusDays(7), TODAY, 14));
    }

    @Test
    void overdueWhenDatePassed() {
        assertEquals(Optional.of(NotificationKind.OVERDUE), ScheduleRules.notification(TODAY.minusDays(1), TODAY, 14));
        assertEquals("overdue", ScheduleRules.status(TODAY.minusDays(5), TODAY, 14));
    }

    @Test
    void nothingWhenFarAwayOrNoDate() {
        assertTrue(ScheduleRules.notification(TODAY.plusDays(15), TODAY, 14).isEmpty());
        assertTrue(ScheduleRules.notification(null, TODAY, 14).isEmpty());
        assertEquals("planned", ScheduleRules.status(TODAY.plusDays(120), TODAY, 14));
    }

    @Test
    void nextDateIsTestDatePlusPeriod() {
        assertEquals(LocalDate.of(2027, 12, 10), ScheduleRules.nextDate(LocalDate.of(2026, 12, 10), 12));
        assertEquals(LocalDate.of(2027, 2, 28), ScheduleRules.nextDate(LocalDate.of(2026, 8, 31), 6));
    }

    @Test
    void notificationsAreThrottled() {
        ScheduleService s = new ScheduleService(null, null, null, null, true, 14, 6, 10);
        Instant t0 = Instant.parse("2026-12-14T06:00:00Z");
        assertTrue(s.shouldPublish(1, NotificationKind.DUE_SOON, t0));
        assertFalse(s.shouldPublish(1, NotificationKind.DUE_SOON, t0.plusSeconds(60)));
        assertTrue(s.shouldPublish(2, NotificationKind.OVERDUE, t0.plusSeconds(60)));
        assertTrue(s.shouldPublish(1, NotificationKind.DUE_SOON, t0.plusSeconds(600)));
    }
}
