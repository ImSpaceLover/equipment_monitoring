package ru.electroshop.monitoring.reports.service;

import ru.electroshop.monitoring.common.model.EquipmentNames;
import ru.electroshop.monitoring.reports.dto.ReportDtos.EventRow;
import ru.electroshop.monitoring.reports.dto.ReportDtos.FailureRow;
import ru.electroshop.monitoring.reports.dto.ReportDtos.ProtocolRow;
import ru.electroshop.monitoring.reports.dto.ReportDtos.Recommendation;
import ru.electroshop.monitoring.reports.dto.ReportDtos.ReportContent;
import ru.electroshop.monitoring.reports.dto.ReportDtos.ScheduleRow;
import ru.electroshop.monitoring.reports.dto.ReportDtos.SummaryRow;
import ru.electroshop.monitoring.reports.dto.ReportDtos.UserRef;
import ru.electroshop.monitoring.reports.dto.ReportDtos.WarningRow;
import ru.electroshop.monitoring.reports.dto.ReportDtos.WorkOrderDto;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Format-neutral layout of a report (title, paragraphs, tables) shared by the PDF and DOCX renderers. */
public final class ReportLayout {
    private static final DateTimeFormatter D = DateTimeFormatter.ofPattern("dd.MM.yyyy");
    private static final DateTimeFormatter DT = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withZone(ZoneOffset.ofHours(3));
    private static final Map<String, String> REPORT_STATUS = Map.of("draft", "черновик", "approved", "утверждён");
    private static final Map<String, String> PROTOCOL_STATUS = Map.of("draft", "черновик", "needs_fix",
            "требует исправления", "approved", "утверждён", "on_signing", "на подписании", "signed", "подписан");
    private static final Map<String, String> WARNING_STATUS = Map.of("active", "активно", "acknowledged", "квитировано",
            "reset", "сброшено");
    private static final Map<String, String> WO_STATUS = Map.of("issued", "выдано", "in_progress", "в работе",
            "done", "выполнено", "cancelled", "отменено");
    private static final Map<String, String> WO_KIND = Map.of("maintenance", "ТО", "extra_test", "внеочередное испытание");
    private static final Map<String, String> FAILURE_STATUS = Map.of("open", "открыт", "resolved", "устранён",
            "closed", "закрыт (устранение подтверждено)");
    private static final Map<String, String> COMPARISON = Map.of(">=", "≥", "<=", "≤", ">", ">", "<", "<");
    /** Kinds of system.health messages that appear in descriptions of failures reported by other services. */
    private static final Map<String, String> HEALTH_KIND = Map.of("STORAGE_ERROR", "ошибка записи в хранилище",
            "SERVICE_DOWN", "сервис недоступен", "NO_DATA", "нет данных", "RESTORED", "восстановлено");
    private static final Map<String, String> FAILURE_KIND = Map.of("connection", "связь", "sensor", "датчик",
            "storage", "хранилище", "other", "прочее");

    public sealed interface Block permits Title, Heading, Para, Table {
    }

    public record Title(String text) implements Block {
    }

    public record Heading(String text) implements Block {
    }

    /** small = footnote style. */
    public record Para(String text, boolean small) implements Block {
    }

    public record Table(List<String> headers, List<List<String>> rows, float[] widths) implements Block {
    }

    private ReportLayout() {
    }

    public static List<Block> layout(ReportContent c) {
        List<Block> b = new ArrayList<>();
        b.add(new Title("ОТЧЁТ О ДИАГНОСТИКЕ ОБОРУДОВАНИЯ № " + c.id()));
        b.add(new Para("Статус: " + REPORT_STATUS.getOrDefault(c.status(), c.status()) + ", редакция " + c.revision()
                + ". Оборудование: " + String.join(", ", c.equipment().stream().map(EquipmentNames::display).toList()) + ".", false));
        b.add(new Para("Период по времени модели (данные АСУ ТП, расчёты, предупреждения, события): "
                + d(c.modelPeriodFrom()) + " - " + d(c.modelPeriodTo())
                + (c.lastModelDay() ? " (последние сутки модели)" : "") + ".", false));
        b.add(new Para("Период по календарному времени (сбои ИС, протоколы испытаний, график, задания на ТО): "
                + d(c.periodFrom()) + " - " + d(c.periodTo()) + ".", false));
        b.add(new Para("Время модели - время эмулятора АСУ ТП (в демо-режиме идёт в 60 раз быстрее). "
                + "Все отметки времени указаны по Москве (UTC+3). Сформирован " + dt(c.generatedAt()) + ".", true));

        b.add(new Heading("1. Сводка по оборудованию (время модели)"));
        List<List<String>> rows = new ArrayList<>();
        for (SummaryRow s : c.summary()) {
            rows.add(List.of(eq(s.equipmentCode()), n(s.maxThetaH(), 1) + (s.maxThetaHAt() == null ? "" : "\n" + dt(s.maxThetaHAt())),
                    n(s.wearMin(), 2), n(s.remainingLifeH(), 0), n(s.remainingLifePct(), 2),
                    s.warningCount() + (s.maxWarningLevel() > 0 ? " (макс. ур. " + s.maxWarningLevel() + ")" : ""),
                    String.valueOf(s.eventCount()), String.valueOf(s.failureCount())));
        }
        b.add(new Table(List.of("ТСН", "Макс. θh, °C", "Износ за период, мин", "Остаточный ресурс, ч",
                "Остаточный ресурс, %", "Предупреждения", "События", "Сбои ИС"), rows,
                new float[]{1f, 1.6f, 1.3f, 1.4f, 1.2f, 1.5f, 1f, 1f}));

        b.add(new Heading("2. Предупреждения (время модели)"));
        if (c.warnings().isEmpty()) {
            b.add(new Para("Предупреждений за период нет.", false));
        } else {
            rows = new ArrayList<>();
            for (WarningRow w : c.warnings()) {
                rows.add(List.of(dt(w.raisedAt()), eq(w.equipmentCode()), String.valueOf(w.level()),
                        "ml".equals(w.source()) ? "ML-модель" : "уставка",
                        w.parameterName() == null ? s(w.parameterCode()) : w.parameterName(), n(w.value(), 2),
                        (w.comparison() == null ? "" : COMPARISON.getOrDefault(w.comparison(), w.comparison()) + " ") + n(w.setpoint(), 2),
                        WARNING_STATUS.getOrDefault(w.status(), s(w.status()))));
            }
            b.add(new Table(List.of("Время", "ТСН", "Уровень", "Источник", "Параметр", "Значение", "Уставка", "Статус"),
                    rows, new float[]{1.5f, 0.8f, 0.8f, 1f, 2.6f, 1f, 1f, 1.1f}));
        }

        b.add(new Heading("3. Сбои информационной системы (календарное время)"));
        if (c.failures().isEmpty()) {
            b.add(new Para("Сбоев за период нет.", false));
        } else {
            rows = new ArrayList<>();
            for (FailureRow f : c.failures()) {
                rows.add(List.of(dt(f.detectedAt()), s(eq(f.equipmentCode())), FAILURE_KIND.getOrDefault(f.kind(), s(f.kind())),
                        s(failureText(f.description())), dt(f.resolvedAt()),
                        FAILURE_STATUS.getOrDefault(f.status(), s(f.status()))));
            }
            b.add(new Table(List.of("Обнаружен", "ТСН", "Вид", "Описание", "Устранён", "Статус"), rows,
                    new float[]{1.4f, 0.8f, 1f, 3.5f, 1.4f, 1f}));
        }

        b.add(new Heading("4. Протоколы испытаний (календарное время)"));
        if (c.protocols().isEmpty()) {
            b.add(new Para("Протоколов с датой испытания в периоде нет.", false));
        } else {
            rows = new ArrayList<>();
            for (ProtocolRow p : c.protocols()) {
                rows.add(List.of(p.number() + " ред. " + p.revision(), eq(p.equipmentCode()), p.testTypeName(),
                        d(p.testDate()), PROTOCOL_STATUS.getOrDefault(p.status(), p.status())));
            }
            b.add(new Table(List.of("Номер", "ТСН", "Вид испытания", "Дата", "Статус"), rows,
                    new float[]{1.6f, 0.8f, 4f, 1.1f, 1.5f}));
        }

        b.add(new Heading("5. События АСУ ТП (время модели)"));
        if (c.events().isEmpty()) {
            b.add(new Para("Событий за период нет.", false));
        } else {
            rows = new ArrayList<>();
            for (EventRow e : c.events()) {
                rows.add(List.of(dt(e.ts()), eq(e.equipmentCode()), e.typeName(), n(e.value(), 0)));
            }
            b.add(new Table(List.of("Время", "ТСН", "Событие", "Ток, А"), rows, new float[]{1.5f, 0.8f, 3f, 1f}));
        }

        b.add(new Heading("6. Просроченные испытания (на дату формирования)"));
        if (c.overdueTests().isEmpty()) {
            b.add(new Para("Просроченных испытаний нет.", false));
        } else {
            rows = new ArrayList<>();
            for (ScheduleRow s : c.overdueTests()) {
                rows.add(List.of(eq(s.equipmentCode()), s.testTypeName(), d(s.nextDate())));
            }
            b.add(new Table(List.of("ТСН", "Вид испытания", "Срок"), rows, new float[]{0.8f, 4f, 1.2f}));
        }

        b.add(new Heading("7. Рекомендации по техническому обслуживанию"));
        rows = new ArrayList<>();
        for (Recommendation r : c.recommendations()) {
            rows.add(List.of(eq(r.equipmentCode()), EquipmentNames.displayText(r.text()),
                    s(EquipmentNames.displayText(r.reason()))));
        }
        b.add(new Table(List.of("ТСН", "Рекомендация", "Основание"), rows, new float[]{0.8f, 4f, 2.5f}));

        b.add(new Heading("8. Задания на ТО"));
        if (c.workOrders() == null || c.workOrders().isEmpty()) {
            b.add(new Para("Заданий не выдано.", false));
        } else {
            rows = new ArrayList<>();
            for (WorkOrderDto w : c.workOrders()) {
                rows.add(List.of(String.valueOf(w.id()), eq(w.equipmentCode()), WO_KIND.getOrDefault(w.kind(), w.kind()),
                        s(EquipmentNames.displayText(w.text())), d(w.dueDate()), WO_STATUS.getOrDefault(w.status(), w.status())));
            }
            b.add(new Table(List.of("№", "ТСН", "Вид", "Содержание", "Срок", "Статус"), rows,
                    new float[]{0.5f, 0.8f, 1.4f, 4f, 1.1f, 1f}));
        }

        b.add(new Heading("9. Утверждение"));
        b.add(new Para("Составил: " + user(c.createdBy()) + ", " + dt(c.createdAt()), false));
        b.add(new Para("Утвердил: " + (c.approvedBy() == null ? "не утверждён" : user(c.approvedBy()) + ", "
                + dt(c.approvedAt())), false));
        return b;
    }

    /** Equipment code as shown in documents: ТСН-1 instead of TSN-1. */
    static String eq(String code) {
        return EquipmentNames.display(code);
    }

    /** Failure description: equipment codes in Cyrillic, "[source] KIND" prefixes of other services in words. */
    static String failureText(String description) {
        if (description == null) {
            return null;
        }
        String t = EquipmentNames.displayText(description);
        for (Map.Entry<String, String> k : HEALTH_KIND.entrySet()) {
            t = t.replace(k.getKey(), k.getValue());
        }
        return t;
    }

    static String user(UserRef u) {
        if (u == null) {
            return "-";
        }
        return u.fullName() != null ? u.fullName() : u.login() != null ? u.login() : "id " + u.id();
    }

    static String d(LocalDate d) {
        return d == null ? "-" : D.format(d);
    }

    static String dt(Instant i) {
        return i == null ? "-" : DT.format(i);
    }

    static String s(String s) {
        return s == null ? "-" : s;
    }

    static String n(Double v, int digits) {
        return v == null ? "-" : String.format(Locale.ROOT, "%." + digits + "f", v);
    }
}
