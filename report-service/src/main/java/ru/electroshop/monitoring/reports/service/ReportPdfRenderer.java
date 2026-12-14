package ru.electroshop.monitoring.reports.service;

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
import ru.electroshop.monitoring.reports.dto.ReportDtos.ReportContent;
import ru.electroshop.monitoring.reports.service.ReportLayout.Block;
import ru.electroshop.monitoring.reports.service.ReportLayout.Heading;
import ru.electroshop.monitoring.reports.service.ReportLayout.Para;
import ru.electroshop.monitoring.reports.service.ReportLayout.Table;
import ru.electroshop.monitoring.reports.service.ReportLayout.Title;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;

/** Report as PDF (OpenPDF, A4 landscape). Cyrillic font DejaVuSans from the classpath (/fonts/, module common). */
@Component
public class ReportPdfRenderer {
    private final BaseFont regular = font("/fonts/DejaVuSans.ttf");
    private final BaseFont bold = font("/fonts/DejaVuSans-Bold.ttf");

    static BaseFont font(String path) {
        try (InputStream in = ReportPdfRenderer.class.getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalStateException("font not found on classpath: " + path);
            }
            return BaseFont.createFont(path.substring(path.lastIndexOf('/') + 1), BaseFont.IDENTITY_H,
                    BaseFont.EMBEDDED, true, in.readAllBytes(), null);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public byte[] render(ReportContent c) {
        Font title = new Font(bold, 14);
        Font h = new Font(bold, 11);
        Font f = new Font(regular, 8.5f);
        Font fb = new Font(bold, 8.5f);
        Font small = new Font(regular, 7.5f, Font.NORMAL, Color.DARK_GRAY);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Document doc = new Document(PageSize.A4.rotate(), 36, 36, 36, 36);
        PdfWriter.getInstance(doc, out);
        doc.open();
        for (Block b : ReportLayout.layout(c)) {
            switch (b) {
                case Title t -> {
                    Paragraph p = new Paragraph(t.text(), title);
                    p.setAlignment(Element.ALIGN_CENTER);
                    p.setSpacingAfter(8);
                    doc.add(p);
                }
                case Heading x -> {
                    Paragraph p = new Paragraph(x.text(), h);
                    p.setSpacingBefore(10);
                    p.setSpacingAfter(4);
                    doc.add(p);
                }
                case Para p -> doc.add(new Paragraph(p.text(), p.small() ? small : f));
                case Table t -> {
                    PdfPTable table = new PdfPTable(t.widths());
                    table.setWidthPercentage(100);
                    for (String head : t.headers()) {
                        PdfPCell cell = new PdfPCell(new Phrase(head, fb));
                        cell.setBackgroundColor(new Color(230, 230, 230));
                        cell.setPadding(3);
                        table.addCell(cell);
                    }
                    table.setHeaderRows(1);
                    for (var row : t.rows()) {
                        for (String v : row) {
                            PdfPCell cell = new PdfPCell(new Phrase(v == null ? "-" : v, f));
                            cell.setPadding(3);
                            table.addCell(cell);
                        }
                    }
                    doc.add(table);
                }
            }
        }
        doc.close();
        return out.toByteArray();
    }
}
