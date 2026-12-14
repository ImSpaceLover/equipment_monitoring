package ru.electroshop.monitoring.common.messages;

import java.time.Instant;
import java.time.LocalDate;

/** Topic notifications (test -> diagnostics). kind = DUE_SOON | OVERDUE. */
public record NotificationMessage(Instant ts, String equipmentId, String testTypeCode, LocalDate dueDate,
                                  String kind) {
}
