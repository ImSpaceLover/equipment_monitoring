package ru.electroshop.monitoring.tests.service;

import ru.electroshop.monitoring.common.model.NotificationKind;

import java.time.LocalDate;
import java.util.Optional;

/** Pure rules of the test schedule (spec 5.3). */
public final class ScheduleRules {
    public static final String PLANNED = "planned";
    public static final String DUE = "due";
    public static final String OVERDUE = "overdue";
    public static final String DONE = "done";

    private ScheduleRules() {
    }

    /** OVERDUE if nextDate &lt; today, DUE_SOON if nextDate &lt;= today + dueSoonDays, otherwise empty. */
    public static Optional<NotificationKind> notification(LocalDate nextDate, LocalDate today, int dueSoonDays) {
        if (nextDate == null) {
            return Optional.empty();
        }
        if (nextDate.isBefore(today)) {
            return Optional.of(NotificationKind.OVERDUE);
        }
        if (!nextDate.isAfter(today.plusDays(dueSoonDays))) {
            return Optional.of(NotificationKind.DUE_SOON);
        }
        return Optional.empty();
    }

    /** Schedule status for a next date: overdue / due / planned. */
    public static String status(LocalDate nextDate, LocalDate today, int dueSoonDays) {
        return notification(nextDate, today, dueSoonDays)
                .map(k -> k == NotificationKind.OVERDUE ? OVERDUE : DUE)
                .orElse(PLANNED);
    }

    /** Next date after an approved test: test date + period. */
    public static LocalDate nextDate(LocalDate testDate, int periodMonths) {
        return testDate.plusMonths(periodMonths);
    }
}
