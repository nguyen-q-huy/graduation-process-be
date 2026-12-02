package com.example.graduationprocessbe.service.report;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import com.example.graduationprocessbe.exception.DocumentGenerationException;

@DisplayName("Các lớp tiện ích service.report")
class ReportUtilsTest {

    static byte[] write(XWPFDocument d) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        d.write(o);
        d.close();
        return o.toByteArray();
    }

    @Nested
    @DisplayName("HtmlText")
    class Html {
        @Test
        @DisplayName("null/rỗng -> chuỗi rỗng; text thường giữ nguyên")
        void plain() {
            assertEquals("", HtmlText.toPlainText(null));
            assertEquals("", HtmlText.toPlainText("   "));
            assertEquals("abc", HtmlText.toPlainText("  abc "));
        }

        @Test
        @DisplayName("HTML được chuyển thành dòng, bullet, tab và unescape")
        void html() {
            String out = HtmlText.toPlainText(
                    "<p>A &amp; B</p><ul><li>one</li><li>two</li></ul><table><tr><td>x</td><td>y</td></tr></table>"
                            + "<br/><p></p><p></p><p></p><p>end&nbsp;</p>");
            assertTrue(out.contains("A & B"));
            assertTrue(out.contains("• one"));
            assertTrue(out.contains("x\ty"));
            assertFalse(out.contains("\n\n\n"));
            assertTrue(out.endsWith("end"));
        }
    }

    @Nested
    @DisplayName("ThesisReportData")
    class Data {
        @Test
        @DisplayName("Placeholder với 2 sinh viên và ngày")
        void placeholders() {
            ThesisReportData d = new ThesisReportData("1", "T", "TE", "Sup",
                    List.of(new ThesisReportData.Student("A", "1"), new ThesisReportData.Student("B", "2")),
                    "c", LocalDate.of(2026, 1, 5), "OK");
            Map<String, String> m = d.toPlaceholders();
            assertEquals("A, B", m.get("studentNames"));
            assertEquals("A - 1\nB - 2", m.get("students"));
            assertEquals("B - 2", m.get("student2"));
            assertEquals("05/01/2026", m.get("createdDate"));
            assertEquals("A", m.get("fullName"));
        }

        @Test
        @DisplayName("Không có sinh viên / ngày thì rỗng")
        void empty() {
            ThesisReportData d = new ThesisReportData("1", "T", "", "", List.of(), "", null, "");
            Map<String, String> m = d.toPlaceholders();
            assertEquals("", m.get("student1"));
            assertEquals("", m.get("student2"));
            assertEquals("", m.get("createdDate"));
            assertEquals("", m.get("studentName"));
        }
    }

    @Nested
    @DisplayName("DocxPlaceholderReplacer")
    class Replacer {
        @Test
        @DisplayName("Thay placeholder tách qua nhiều run, bảng, header, footer, xuống dòng, giá trị thiếu")
        void replace() throws Exception {
            XWPFDocument doc = new XWPFDocument();
            XWPFParagraph p = doc.createParagraph();
            p.createRun().setText("Hello ${na");
            p.createRun().setText("me} and ${missing}!");
            XWPFParagraph noPh = doc.createParagraph();
            noPh.createRun().setText("plain");
            XWPFParagraph noMatch = doc.createParagraph();
            noMatch.createRun().setText("cost ${ bad key }");
            doc.createParagraph(); // no runs
            XWPFParagraph emptyRuns = doc.createParagraph();
            emptyRuns.getCTP().addNewR(); // run with no text
            XWPFTable t = doc.createTable(1, 1);
            t.getRow(0).getCell(0).setText("${multi}");
            doc.createHeader(org.apache.poi.wp.usermodel.HeaderFooterType.DEFAULT).createParagraph().createRun().setText("H ${name}");
            doc.createFooter(org.apache.poi.wp.usermodel.HeaderFooterType.DEFAULT).createParagraph().createRun().setText("F ${name}");

            java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
            doc.write(bytes);
            doc.close();
            // headers/footers are only listed on a document that was read from a file
            XWPFDocument loaded = new XWPFDocument(new java.io.ByteArrayInputStream(bytes.toByteArray()));

            new DocxPlaceholderReplacer(Map.of("name", "Bob", "multi", "l1\r\nl2\rl3")).replaceIn(loaded);

            assertEquals("Hello Bob and !", loaded.getParagraphs().get(0).getText());
            assertEquals("plain", loaded.getParagraphs().get(1).getText());
            assertEquals("cost ${ bad key }", loaded.getParagraphs().get(2).getText());
            String cell = loaded.getTables().get(0).getRow(0).getCell(0).getText();
            assertTrue(cell.contains("l1") && cell.contains("l3"));
            assertEquals("H Bob", loaded.getHeaderList().get(0).getText().strip());
            assertEquals("F Bob", loaded.getFooterList().get(0).getText().strip());
            loaded.close();
        }

        @Test
        @DisplayName("Đoạn có placeholder nhưng không có run thì bỏ qua")
        void noRuns() throws Exception {
            XWPFDocument doc = new XWPFDocument();
            XWPFParagraph p = doc.createParagraph();
            XWPFRun r = p.createRun();
            r.setText("${x}");
            p.removeRun(0);
            new DocxPlaceholderReplacer(Map.of("x", "y")).replaceIn(doc);
            assertEquals(0, p.getRuns().size());
            doc.close();
        }
    }

    @Nested
    @DisplayName("DocxPdfConverter")
    class Converter {
        @Test
        @DisplayName("Chuyển docx nhỏ (có bảng không viền) sang PDF")
        void convert() throws Exception {
            XWPFDocument doc = new XWPFDocument();
            doc.createParagraph().createRun().setText("Xin chào thế giới");
            XWPFTable t = doc.createTable(1, 2);
            t.setTopBorder(org.apache.poi.xwpf.usermodel.XWPFTable.XWPFBorderType.SINGLE, 4, 0, "000000");
            for (int i = 0; i < 2; i++) {
                var tcPr = t.getRow(0).getCell(i).getCTTc().addNewTcPr();
                var b = tcPr.addNewTcBorders();
                b.addNewTop().setVal(org.openxmlformats.schemas.wordprocessingml.x2006.main.STBorder.NONE);
                b.addNewLeft().setVal(org.openxmlformats.schemas.wordprocessingml.x2006.main.STBorder.NIL);
                b.addNewBottom().setVal(org.openxmlformats.schemas.wordprocessingml.x2006.main.STBorder.NONE);
                b.addNewRight().setVal(org.openxmlformats.schemas.wordprocessingml.x2006.main.STBorder.NONE);
            }
            XWPFTable t2 = doc.createTable(1, 1);
            t2.setTopBorder(org.apache.poi.xwpf.usermodel.XWPFTable.XWPFBorderType.SINGLE, 4, 0, "000000");
            t2.getRow(0).getCell(0).setText("bordered");
            byte[] pdf = new DocxPdfConverter().convert(write(doc));
            assertTrue(pdf.length > 100);
            assertEquals("%PDF", new String(pdf, 0, 4));
        }

        @Test
        @DisplayName("Dữ liệu không phải docx ném DocumentGenerationException")
        void invalid() {
            assertThrows(DocumentGenerationException.class, () -> new DocxPdfConverter().convert(new byte[] {1, 2, 3}));
        }
    }
}
