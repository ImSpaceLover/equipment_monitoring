package ru.electroshop.monitoring.tests.service;

import org.junit.jupiter.api.Test;
import org.openpdf.text.pdf.PdfReader;
import org.openpdf.text.pdf.parser.PdfTextExtractor;
import ru.electroshop.monitoring.tests.dto.Dtos.ConditionRow;
import ru.electroshop.monitoring.tests.dto.Dtos.InstrumentDto;
import ru.electroshop.monitoring.tests.dto.Dtos.Note;
import ru.electroshop.monitoring.tests.dto.Dtos.ProtocolDetailDto;
import ru.electroshop.monitoring.tests.dto.Dtos.Remark;
import ru.electroshop.monitoring.tests.dto.Dtos.ResultRow;
import ru.electroshop.monitoring.tests.dto.Dtos.RevisionRef;
import ru.electroshop.monitoring.tests.dto.Dtos.UserRef;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProtocolPdfRendererTest {

    @Test
    void rendersValidPdfWithCyrillic() throws Exception {
        ProtocolDetailDto p = new ProtocolDetailDto(1, "П-2026-0001", 1, null, null, 1, "TSN-1",
                "Рабочий ТСН-1 (10BBT01)", "INSULATION_RESISTANCE", "Измерение сопротивления изоляции обмоток",
                "electrical", "СТО 34.01-23.1-001-2026", "Объём и нормы испытаний электрооборудования", "5.2",
                LocalDate.of(2026, 12, 10), "needs_fix", "remarks",
                new InstrumentDto(1, "Мегаомметр MIC-2510", "MIC2510-04417", LocalDate.of(2027, 9, 30), false), null,
                List.of(new ResultRow("INSULATION_R", "Сопротивление изоляции обмоток R60", "MOhm", 250.0, "invalid",
                        "TEST_CONDITIONS", "Условия испытаний не соответствуют нормам", 300.0, null, false)),
                List.of(new ConditionRow("AIR_HUMIDITY", "Относительная влажность воздуха при испытании", "%", 80.0,
                        null, 70.0, false)),
                List.of(new Remark("AIR_HUMIDITY", "TEST_CONDITIONS", "Влажность 80 % выше допустимой 70 %")),
                List.of(new Note("INSULATION_R", "R60 ниже нормы")),
                List.of(new RevisionRef(1, 1, "needs_fix", LocalDate.of(2026, 12, 10), Instant.now())),
                new UserRef(1, "lab", "Иванова А. С. (лаборатория)"), Instant.now(), null, null);
        byte[] pdf = new ProtocolPdfRenderer().render(p);
        assertTrue(pdf.length > 1000);
        assertEquals("%PDF", new String(pdf, 0, 4, StandardCharsets.ISO_8859_1));
        PdfReader reader = new PdfReader(pdf);
        String text = new PdfTextExtractor(reader).getTextFromPage(1);
        assertTrue(text.contains("П-2026-0001"), text);
        assertTrue(text.contains("Иванова"), text);
        // display names instead of implementation codes
        assertTrue(text.contains("ТСН-1 - Рабочий ТСН-1"), text);
        assertTrue(text.contains("требует исправления"), text);
        assertTrue(text.contains("МОм"), text);
        assertTrue(text.contains("условия испытаний не соответствуют нормам"), text);
        for (String raw : List.of("TSN", "INSULATION_RESISTANCE", "TEST_CONDITIONS", "MOhm", "needs_fix", "remarks")) {
            assertFalse(text.contains(raw), raw + " in " + text);
        }
        reader.close();
    }
}
