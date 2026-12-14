package ru.electroshop.monitoring.reports.service;

import org.apache.poi.xwpf.extractor.XWPFWordExtractor;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.Test;
import org.openpdf.text.pdf.PdfReader;
import org.openpdf.text.pdf.parser.PdfTextExtractor;
import ru.electroshop.monitoring.reports.dto.ReportDtos.EventRow;
import ru.electroshop.monitoring.reports.dto.ReportDtos.FailureRow;
import ru.electroshop.monitoring.reports.dto.ReportDtos.ProtocolRow;
import ru.electroshop.monitoring.reports.dto.ReportDtos.Recommendation;
import ru.electroshop.monitoring.reports.dto.ReportDtos.ReportContent;
import ru.electroshop.monitoring.reports.dto.ReportDtos.SummaryRow;
import ru.electroshop.monitoring.reports.dto.ReportDtos.TimeBase;
import ru.electroshop.monitoring.reports.dto.ReportDtos.UserRef;
import ru.electroshop.monitoring.reports.dto.ReportDtos.WarningRow;
import ru.electroshop.monitoring.reports.dto.ReportDtos.WorkOrderDto;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReportRenderersTest {

    static ReportContent sample() {
        LocalDate d = LocalDate.of(2026, 7, 10);
        Instant t = Instant.parse("2026-07-10T14:00:00Z");
        UserRef eng = new UserRef(3, "engineer", "Сидоров К. П. (инженер электроцеха)");
        return new ReportContent(7, "approved", 1, LocalDate.of(2026, 12, 14), LocalDate.of(2026, 12, 14), d, d, true,
                List.of(new TimeBase("summary", "model", d, d)), Instant.now(), List.of("TSN-1", "TSN-2"),
                List.of(new SummaryRow("TSN-1", "Рабочий ТСН-1", 118.2, t, 35.5, 4320000.0, 4320035.5, 107999.4,
                        59.99, 2, 3, 1, 1),
                        new SummaryRow("TSN-2", "Рабочий ТСН-2", null, null, null, null, null, null, null, 0, 0, 0, 0)),
                List.of(new WarningRow(1L, "TSN-1", t, 3, "rule", "THETA_H",
                        "Температура наиболее нагретой точки обмотки", 116.4, 116.0, ">=", "active", null, null)),
                List.of(new FailureRow(1L, "connection", "TSN-1", 3, "Нет данных по каналу", t, null, "open")),
                List.of(new ProtocolRow(1, "П-2026-0001", 2, "TSN-1", "INSULATION_RESISTANCE",
                        "Измерение сопротивления изоляции обмоток", LocalDate.of(2026, 12, 14), "approved")),
                List.of(new EventRow(1L, "TSN-1", "SHORT_CIRCUIT", "Сквозное короткое замыкание", t, 19245.0)),
                List.of(),
                List.of(new Recommendation("TSN-1", "EXTRA_TEST", "Рекомендуется внеочередное испытание: X", "уровень 3")),
                List.of(new WorkOrderDto(1, 7, "TSN-1", "Рабочий ТСН-1", "extra_test", 1, "INSULATION_RESISTANCE",
                        "Измерение сопротивления изоляции обмоток", "Провести испытание", LocalDate.of(2026, 12, 20),
                        "issued", eng, Instant.now())),
                eng, Instant.now(), eng, Instant.now());
    }

    @Test
    void pdfIsValid() throws Exception {
        byte[] pdf = new ReportPdfRenderer().render(sample());
        assertEquals("%PDF", new String(pdf, 0, 4, StandardCharsets.ISO_8859_1));
        PdfReader reader = new PdfReader(pdf);
        StringBuilder text = new StringBuilder();
        for (int i = 1; i <= reader.getNumberOfPages(); i++) {
            text.append(new PdfTextExtractor(reader).getTextFromPage(i));
        }
        reader.close();
        assertTrue(text.toString().contains("ОТЧЁТ О ДИАГНОСТИКЕ"), text.toString());
        assertTrue(text.toString().contains("Сидоров"));
    }

    @Test
    void docxOpensWithPoi() throws Exception {
        byte[] docx = new ReportDocxRenderer().render(sample());
        assertTrue(docx.length > 1000);
        try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(docx));
             XWPFWordExtractor ex = new XWPFWordExtractor(doc)) {
            assertTrue(doc.getTables().size() >= 5);
            String text = ex.getText();
            assertTrue(text.contains("ОТЧЁТ О ДИАГНОСТИКЕ ОБОРУДОВАНИЯ № 7"));
            assertTrue(text.contains("П-2026-0001"));
            assertTrue(text.contains("Рекомендуется внеочередное испытание"));
        }
    }
}
