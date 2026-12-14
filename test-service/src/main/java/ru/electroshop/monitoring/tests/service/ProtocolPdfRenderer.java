package ru.electroshop.monitoring.tests.service;

import org.openpdf.text.Document;
import org.openpdf.text.Element;
import org.openpdf.text.Font;
import org.openpdf.text.PageSize;
import org.openpdf.text.Paragraph;
import org.openpdf.text.Phrase;
import org.openpdf.text.pdf.BaseFont;
import org.openpdf.text.pdf.PdfPCell;
import org.openpdf.text.pdf.PdfPTable;
import org.openpdf.text.pdf.PdfWriter;
import org.springframework.stereotype.Component;
import ru.electroshop.monitoring.common.model.EquipmentNames;
import ru.electroshop.monitoring.common.model.ReasonCodes;
import ru.electroshop.monitoring.common.model.Units;
import ru.electroshop.monitoring.tests.dto.Dtos.ConditionRow;
import ru.electroshop.monitoring.tests.dto.Dtos.InstrumentDto;
import ru.electroshop.monitoring.tests.dto.Dtos.Note;
import ru.electroshop.monitoring.tests.dto.Dtos.ProtocolDetailDto;
import ru.electroshop.monitoring.tests.dto.Dtos.Remark;
import ru.electroshop.monitoring.tests.dto.Dtos.ResultRow;
import ru.electroshop.monitoring.tests.dto.Dtos.UserRef;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

/** Printable protocol (OpenPDF). Cyrillic font DejaVuSans is loaded from the classpath (/fonts/, module common). */
@Component
public class ProtocolPdfRenderer {
    private static final DateTimeFormatter D = DateTimeFormatter.ofPattern("dd.MM.yyyy");
    private static final DateTimeFormatter DT = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withZone(ZoneId.of("UTC"));
    private static final Map<String, String> STATUS = Map.of("draft", "черновик", "needs_fix", "требует исправления",
            "approved", "утверждён", "on_signing", "на подписании", "signed", "подписан");
    private static final Map<String, String> VALIDATION = Map.of("pending", "проверка не завершена",
            "ok", "замечаний нет", "remarks", "есть замечания");

    /** Names of table invalid_reason (codes of validation remarks). */
    private static final Map<String, String> REASON = Map.of(
            ReasonCodes.TEST_CONDITIONS, "условия испытаний не соответствуют нормам",
            ReasonCodes.INSTRUMENT_VERIFICATION, "просрочена поверка средства измерений",
            ReasonCodes.UNIT_RANGE, "значение вне допустимого диапазона единиц измерения",
            ReasonCodes.RANGE, "выход за допустимый диапазон",
            ReasonCodes.NO_VALID_DATA, "нет достоверных значений");

    private final BaseFont regular;
    private final BaseFont bold;

    public ProtocolPdfRenderer() {
        this.regular = font("/fonts/DejaVuSans.ttf");
        this.bold = font("/fonts/DejaVuSans-Bold.ttf");
    }

    static BaseFont font(String path) {
        try (InputStream in = ProtocolPdfRenderer.class.getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalStateException("font not found on classpath: " + path);
            }
            byte[] bytes = in.readAllBytes();
            String name = path.substring(path.lastIndexOf('/') + 1);
            return BaseFont.createFont(name, BaseFont.IDENTITY_H, BaseFont.EMBEDDED, true, bytes, null);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public byte[] render(ProtocolDetailDto p) {
        Font title = new Font(bold, 14);
        Font h = new Font(bold, 11);
        Font f = new Font(regular, 9);
        Font fb = new Font(bold, 9);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Document doc = new Document(PageSize.A4, 40, 40, 40, 40);
        PdfWriter.getInstance(doc, out);
        doc.open();

        Paragraph t = new Paragraph("ПРОТОКОЛ ИСПЫТАНИЯ № " + p.number() + " (редакция " + p.revision() + ")", title);
        t.setAlignment(Element.ALIGN_CENTER);
        doc.add(t);
        Paragraph st = new Paragraph("Статус: " + STATUS.getOrDefault(p.status(), p.status())
                + "; проверка условий: " + VALIDATION.getOrDefault(p.validationState(), p.validationState()), f);
        st.setAlignment(Element.ALIGN_CENTER);
        st.setSpacingAfter(10);
        doc.add(st);

        PdfPTable info = new PdfPTable(new float[]{1.3f, 3f});
        info.setWidthPercentage(100);
        row(info, "Оборудование", EquipmentNames.display(p.equipmentCode()) + " - " + p.equipmentName(), fb, f);
        row(info, "Вид испытания", p.testTypeName() != null ? p.testTypeName() : nz(p.testTypeCode()), fb, f);
        row(info, "Лаборатория", "electrical".equals(p.laboratory()) ? "электротехническая" : "химическая", fb, f);
        row(info, "Нормативный документ", nz(p.regulationCode()) + (p.regulationTitle() == null ? "" : " «" + p.regulationTitle() + "»")
                + (p.clause() == null ? "" : ", п. " + p.clause()), fb, f);
        row(info, "Дата испытания", p.testDate() == null ? "-" : D.format(p.testDate()), fb, f);
        InstrumentDto ins = p.instrument();
        row(info, "Средство измерений", ins == null ? "-" : ins.name() + ", зав. № " + ins.serialNo()
                + ", поверка до " + (ins.verifiedUntil() == null ? "-" : D.format(ins.verifiedUntil()))
                + (ins.verificationExpired() ? " (ПРОСРОЧЕНА)" : ""), fb, f);
        if (p.sample() != null) {
            row(info, "Образец", p.sample().sampleNo() + ", отобран " + dt(p.sample().takenAt())
                    + (p.sample().takenBy() == null ? "" : ", " + name(p.sample().takenBy())), fb, f);
        }
        if (p.previousId() != null) {
            row(info, "Предыдущая редакция", "редакция " + Math.max(1, p.revision() - 1) + " (запись № " + p.previousId() + ")", fb, f);
        }
        doc.add(info);

        section(doc, "Условия испытания", h);
        List<ConditionRow> conds = new java.util.ArrayList<>(p.conditions());
        if (p.sample() != null) {
            conds.addAll(p.sample().conditions());
        }
        if (conds.isEmpty()) {
            doc.add(new Paragraph("не указаны", f));
        } else {
            PdfPTable c = table(new float[]{3f, 1f, 1f, 1.6f, 1.2f}, fb, "Параметр", "Значение", "Ед.", "Допустимо", "Соответствие");
            for (ConditionRow r : conds) {
                cell(c, r.name(), f);
                cell(c, ProtocolService.fmt(r.value()), f);
                cell(c, nz(Units.display(r.unit())), f);
                cell(c, range(r.min(), r.max()), f);
                cell(c, r.ok() == null ? "-" : r.ok() ? "да" : "НЕТ", f);
            }
            doc.add(c);
        }

        section(doc, "Результаты испытания", h);
        PdfPTable rt = table(new float[]{3f, 1f, 0.8f, 1.4f, 1f, 1.6f}, fb, "Параметр", "Значение", "Ед.", "Норма",
                "В норме", "Достоверность");
        for (ResultRow r : p.results()) {
            cell(rt, r.name(), f);
            cell(rt, ProtocolService.fmt(r.value()), f);
            cell(rt, nz(Units.display(r.unit())), f);
            cell(rt, range(r.normMin(), r.normMax()), f);
            cell(rt, r.inNorm() == null ? "-" : r.inNorm() ? "да" : "НЕТ", f);
            cell(rt, "valid".equals(r.validity()) ? "достоверно" : "недостоверно: " + nz(r.reasonName()), f);
        }
        doc.add(rt);

        section(doc, "Замечания проверки", h);
        if (p.remarks().isEmpty()) {
            doc.add(new Paragraph("pending".equals(p.validationState()) ? "проверка ещё не завершена" : "нет", f));
        } else {
            for (Remark r : p.remarks()) {
                doc.add(new Paragraph("• " + nz(r.message()) + (r.reasonCode() == null ? ""
                        : " (" + REASON.getOrDefault(r.reasonCode(), "замечание проверки") + ")"), f));
            }
        }
        if (!p.notes().isEmpty()) {
            section(doc, "Примечания (значения вне нормы)", h);
            for (Note n : p.notes()) {
                doc.add(new Paragraph("• " + nz(n.message()), f));
            }
        }

        section(doc, "Подписи", h);
        PdfPTable sig = new PdfPTable(new float[]{1.3f, 3f});
        sig.setWidthPercentage(100);
        row(sig, "Составил", name(p.createdBy()) + ", " + dt(p.createdAt()), fb, f);
        row(sig, "Утвердил", p.approvedBy() == null ? "не утверждён" : name(p.approvedBy()) + ", " + dt(p.approvedAt()), fb, f);
        doc.add(sig);
        Paragraph foot = new Paragraph("Время указано в UTC. Протокол утверждается в системе без электронной подписи.",
                new Font(regular, 7, Font.NORMAL, Color.GRAY));
        foot.setSpacingBefore(12);
        doc.add(foot);
        doc.close();
        return out.toByteArray();
    }

    private static void section(Document doc, String text, Font h) {
        Paragraph p = new Paragraph(text, h);
        p.setSpacingBefore(10);
        p.setSpacingAfter(4);
        doc.add(p);
    }

    private static PdfPTable table(float[] widths, Font fb, String... headers) {
        PdfPTable t = new PdfPTable(widths);
        t.setWidthPercentage(100);
        for (String s : headers) {
            PdfPCell c = new PdfPCell(new Phrase(s, fb));
            c.setBackgroundColor(new Color(230, 230, 230));
            t.addCell(c);
        }
        t.setHeaderRows(1);
        return t;
    }

    private static void row(PdfPTable t, String k, String v, Font fb, Font f) {
        cell(t, k, fb);
        cell(t, v, f);
    }

    private static void cell(PdfPTable t, String v, Font f) {
        PdfPCell c = new PdfPCell(new Phrase(v == null ? "-" : v, f));
        c.setPadding(3);
        t.addCell(c);
    }

    static String range(Double min, Double max) {
        if (min == null && max == null) {
            return "-";
        }
        if (min != null && max != null) {
            return ProtocolService.fmt(min) + " ... " + ProtocolService.fmt(max);
        }
        return min != null ? "не ниже " + ProtocolService.fmt(min) : "не выше " + ProtocolService.fmt(max);
    }

    private static String name(UserRef u) {
        if (u == null) {
            return "-";
        }
        return u.fullName() != null ? u.fullName() : u.login() != null ? u.login() : "id " + u.id();
    }

    private static String dt(Instant i) {
        return i == null ? "-" : DT.format(i);
    }

    private static String nz(String s) {
        return s == null ? "-" : s;
    }
}
