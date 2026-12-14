package ru.electroshop.monitoring.reports.service;

import org.apache.poi.xwpf.usermodel.ParagraphAlignment;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTPageSz;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTSectPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STPageOrientation;
import org.springframework.stereotype.Component;
import ru.electroshop.monitoring.reports.dto.ReportDtos.ReportContent;
import ru.electroshop.monitoring.reports.service.ReportLayout.Block;
import ru.electroshop.monitoring.reports.service.ReportLayout.Heading;
import ru.electroshop.monitoring.reports.service.ReportLayout.Para;
import ru.electroshop.monitoring.reports.service.ReportLayout.Table;
import ru.electroshop.monitoring.reports.service.ReportLayout.Title;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigInteger;
import java.util.List;

/** Report as DOCX (Apache POI XWPF, A4 landscape). */
@Component
public class ReportDocxRenderer {
    private static final String FONT = "Times New Roman";

    public byte[] render(ReportContent c) {
        try (XWPFDocument doc = new XWPFDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            CTSectPr sect = doc.getDocument().getBody().addNewSectPr();
            CTPageSz size = sect.addNewPgSz();
            size.setOrient(STPageOrientation.LANDSCAPE);
            size.setW(BigInteger.valueOf(16838));
            size.setH(BigInteger.valueOf(11906));
            for (Block b : ReportLayout.layout(c)) {
                switch (b) {
                    case Title t -> text(doc, t.text(), 14, true, ParagraphAlignment.CENTER);
                    case Heading h -> text(doc, h.text(), 12, true, ParagraphAlignment.LEFT);
                    case Para p -> text(doc, p.text(), p.small() ? 9 : 10, false, ParagraphAlignment.LEFT);
                    case Table t -> table(doc, t);
                }
            }
            doc.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void text(XWPFDocument doc, String text, int size, boolean bold, ParagraphAlignment align) {
        XWPFParagraph p = doc.createParagraph();
        p.setAlignment(align);
        XWPFRun r = p.createRun();
        r.setFontFamily(FONT);
        r.setFontSize(size);
        r.setBold(bold);
        r.setText(text);
    }

    private static void table(XWPFDocument doc, Table t) {
        XWPFTable table = doc.createTable(t.rows().size() + 1, t.headers().size());
        table.setWidth("100%");
        fill(table.getRow(0), t.headers(), true);
        for (int i = 0; i < t.rows().size(); i++) {
            fill(table.getRow(i + 1), t.rows().get(i), false);
        }
        doc.createParagraph();
    }

    private static void fill(XWPFTableRow row, List<String> values, boolean header) {
        for (int i = 0; i < values.size(); i++) {
            XWPFTableCell cell = row.getCell(i);
            if (header) {
                cell.setColor("E6E6E6");
            }
            XWPFParagraph p = cell.getParagraphs().get(0);
            String[] lines = (values.get(i) == null ? "-" : values.get(i)).split("\n");
            XWPFRun r = p.createRun();
            r.setFontFamily(FONT);
            r.setFontSize(9);
            r.setBold(header);
            for (int k = 0; k < lines.length; k++) {
                if (k > 0) {
                    r.addBreak();
                }
                r.setText(lines[k]);
            }
        }
    }
}
