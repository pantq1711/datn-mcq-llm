package com.datn.mcq.assignment.service;

import com.datn.mcq.assignment.service.ScoreboardXlsxWriter.Meta;
import com.datn.mcq.assignment.service.ScoreboardXlsxWriter.Row;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Kiểm thử đơn vị cho {@link ScoreboardXlsxWriter} (hàm thuần, không DB): cấu trúc OOXML 2 sheet, bảng thuần ở sheet 1,
 * tổng kết ở sheet 2, thoát công thức, loại ký tự điều khiển XML 1.0, thoát & < > " ', tiếng Việt có dấu, bài 0 lượt và
 * đặt tên file an toàn.
 */
class ScoreboardXlsxWriterTest {

    private static final String NS = "http://schemas.openxmlformats.org/spreadsheetml/2006/main";

    private Map<String, byte[]> unzip(byte[] bytes) throws Exception {
        Map<String, byte[]> out = new HashMap<>();
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            ZipEntry e;
            while ((e = zis.getNextEntry()) != null) {
                out.put(e.getName(), zis.readAllBytes());
            }
        }
        return out;
    }

    private Document xml(byte[] bytes) throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setNamespaceAware(true);
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        return f.newDocumentBuilder().parse(new ByteArrayInputStream(bytes));
    }

    private List<List<String>> cellValues(Document sheet) {
        NodeList rowNodes = sheet.getElementsByTagNameNS(NS, "row");
        List<List<String>> rows = new ArrayList<>();
        for (int i = 0; i < rowNodes.getLength(); i++) {
            NodeList cells = ((Element) rowNodes.item(i)).getElementsByTagNameNS(NS, "c");
            List<String> row = new ArrayList<>();
            for (int j = 0; j < cells.getLength(); j++) {
                Element c = (Element) cells.item(j);
                String t = c.getAttribute("t");
                if ("inlineStr".equals(t)) {
                    NodeList ts = c.getElementsByTagNameNS(NS, "t");
                    row.add(ts.getLength() > 0 ? ts.item(0).getTextContent() : null);
                } else {
                    NodeList vs = c.getElementsByTagNameNS(NS, "v");
                    row.add(vs.getLength() > 0 ? vs.item(0).getTextContent() : null);
                }
            }
            rows.add(row);
        }
        return rows;
    }

    private Map<String, String> summary(Document sheet2) {
        Map<String, String> map = new LinkedHashMap<>();
        List<List<String>> rows = cellValues(sheet2);
        for (int i = 1; i < rows.size(); i++) {
            map.put(rows.get(i).get(0), rows.get(i).get(1));
        }
        return map;
    }

    @Test
    void writesPureTableOnSheet1AndSummaryOnSheet2() throws Exception {
        Meta meta = new Meta("Đề kiểm tra Đại số 8", "AB12CD34EF", true, 10, new BigDecimal("10.00"),
                LocalDateTime.of(2026, 11, 29, 21, 30), List.of("8A1"), List.of(AttemptRules.SUBMITTED));
        List<Row> rows = List.of(
                new Row("8A1", null, "Nguyễn Đỗ Phương Thảo", new BigDecimal("8.75"), new BigDecimal("8.75"),
                        14, 16, LocalDateTime.of(2026, 11, 29, 8, 0, 0),
                        LocalDateTime.of(2026, 11, 29, 8, 25, 9), AttemptRules.SUBMITTED, false),
                new Row("8A1", null, "Trần Văn Bình", new BigDecimal("6.25"), new BigDecimal("6.25"),
                        10, 16, LocalDateTime.of(2026, 11, 29, 8, 0, 0),
                        LocalDateTime.of(2026, 11, 29, 9, 5, 3), AttemptRules.SUBMITTED, true)
        );

        Map<String, byte[]> files = unzip(ScoreboardXlsxWriter.write(meta, rows));
        Document wb = xml(files.get("xl/workbook.xml"));
        NodeList sheets = wb.getElementsByTagNameNS(NS, "sheet");
        assertEquals(2, sheets.getLength());
        assertEquals("Bảng điểm", ((Element) sheets.item(0)).getAttribute("name"));
        assertEquals("Tổng kết", ((Element) sheets.item(1)).getAttribute("name"));

        Document s1 = xml(files.get("xl/worksheets/sheet1.xml"));
        Element pane = (Element) s1.getElementsByTagNameNS(NS, "pane").item(0);
        assertEquals("1", pane.getAttribute("ySplit"));
        assertEquals("frozen", pane.getAttribute("state"));
        Element autoFilter = (Element) s1.getElementsByTagNameNS(NS, "autoFilter").item(0);
        assertEquals("A1:J3", autoFilter.getAttribute("ref"));

        List<List<String>> table = cellValues(s1);
        assertEquals(3, table.size());
        assertEquals("#", table.get(0).get(0));
        assertEquals("Họ và tên", table.get(0).get(2));
        assertEquals("Nguyễn Đỗ Phương Thảo", table.get(1).get(2));
        assertEquals("8.75", table.get(1).get(3));
        assertEquals("14/16", table.get(1).get(5));
        assertEquals("29/11/2026 08:25:09", table.get(1).get(6));
        assertEquals("25:09", table.get(1).get(7));
        assertEquals("Đã nộp", table.get(1).get(8));
        assertNull(table.get(1).get(9));
        assertEquals("1:05:03", table.get(2).get(7));
        assertEquals("Trùng tên", table.get(2).get(9));

        Map<String, String> sum = summary(xml(files.get("xl/worksheets/sheet2.xml")));
        assertEquals("Đề kiểm tra Đại số 8", sum.get("Tên bài giao"));
        assertEquals("AB12CD34EF", sum.get("Mã bài"));
        assertEquals("29/11/2026 21:30", sum.get("Ngày xuất"));
        assertEquals("8A1", sum.get("Lọc theo lớp"));
        assertEquals("Đã nộp", sum.get("Lọc theo trạng thái"));
        assertEquals("2", sum.get("Tổng số lượt"));
        assertEquals("2", sum.get("Số lượt đã nộp"));
        assertEquals("1", sum.get("Số lượt trùng"));
        assertEquals("7.50", sum.get("Điểm trung bình (thang 10)"));
        assertEquals("8.75", sum.get("Điểm cao nhất (thang 10)"));
        assertEquals("6.25", sum.get("Điểm thấp nhất (thang 10)"));
    }

    @Test
    void stripsInvalidXml10ControlCharsEscapesXmlEntitiesAndNeutralizesFormulas() throws Exception {
        String dirtyTitle = "Đề \u0000A & B <C> \"D\" 'E'\u0007\u000B\u000C\u001F";
        Meta meta = new Meta(dirtyTitle, "ZX98CV76BN", true, 4, new BigDecimal("2.00"),
                LocalDateTime.of(2026, 11, 29, 10, 0), List.of(), List.of());
        List<Row> rows = List.of(
                new Row("8A1", null, "=SUM(A1:A2)\u0000\u0008", null, null, null, null,
                        LocalDateTime.of(2026, 11, 29, 9, 0), null, AttemptRules.IN_PROGRESS, false),
                new Row("8A1", null, "  +1+1", null, null, null, null,
                        LocalDateTime.of(2026, 11, 29, 9, 1), null, AttemptRules.IN_PROGRESS, false),
                new Row("8A1", null, "-2+3", null, null, null, null,
                        LocalDateTime.of(2026, 11, 29, 9, 2), null, AttemptRules.IN_PROGRESS, false),
                new Row("8A1", null, "@cmd", null, null, null, null,
                        LocalDateTime.of(2026, 11, 29, 9, 3), null, AttemptRules.IN_PROGRESS, false),
                new Row("8A1", null, "\t=evil", null, null, null, null,
                        LocalDateTime.of(2026, 11, 29, 9, 4), null, AttemptRules.IN_PROGRESS, false),
                new Row("8A1", null, "Nguyễn <A & B> \"C\" 'D'\u000B\u001F", null, null, null, null,
                        LocalDateTime.of(2026, 11, 29, 9, 5), null, AttemptRules.EXPIRED, false)
        );

        Map<String, byte[]> files = unzip(ScoreboardXlsxWriter.write(meta, rows));
        Document s1 = xml(files.get("xl/worksheets/sheet1.xml"));
        Document s2 = xml(files.get("xl/worksheets/sheet2.xml"));

        assertEquals(0, s1.getElementsByTagNameNS(NS, "f").getLength());
        assertEquals(0, s2.getElementsByTagNameNS(NS, "f").getLength());

        List<List<String>> table = cellValues(s1);
        assertEquals("'=SUM(A1:A2)", table.get(1).get(2));
        assertEquals("'  +1+1", table.get(2).get(2));
        assertEquals("'-2+3", table.get(3).get(2));
        assertEquals("'@cmd", table.get(4).get(2));
        assertEquals("'\t=evil", table.get(5).get(2));
        assertEquals("Nguyễn <A & B> \"C\" 'D'", table.get(6).get(2));

        Map<String, String> sum = summary(s2);
        assertEquals("Đề A & B <C> \"D\" 'E'", sum.get("Tên bài giao"));
        assertNull(sum.get("Điểm trung bình (thang 10)"));
        assertNull(sum.get("Điểm cao nhất (thang 10)"));
        assertNull(sum.get("Điểm thấp nhất (thang 10)"));
    }

    @Test
    void zeroRowsProducesValidWorkbookWithHeaderOnlyAndEmptyStats() throws Exception {
        Meta meta = new Meta("Bài trống", "EMPTY12345", false, 4, new BigDecimal("2.00"),
                LocalDateTime.of(2026, 11, 29, 10, 0), List.of(), List.of());
        Map<String, byte[]> files = unzip(ScoreboardXlsxWriter.write(meta, List.of()));
        Document s1 = xml(files.get("xl/worksheets/sheet1.xml"));
        Document s2 = xml(files.get("xl/worksheets/sheet2.xml"));

        List<List<String>> table = cellValues(s1);
        assertEquals(1, table.size());
        assertEquals("#", table.get(0).get(0));
        assertEquals("Số thứ tự", table.get(0).get(2));
        assertEquals("A1:J1", ((Element) s1.getElementsByTagNameNS(NS, "autoFilter").item(0)).getAttribute("ref"));

        Map<String, String> sum = summary(s2);
        assertEquals("0", sum.get("Tổng số lượt"));
        assertEquals("0", sum.get("Số lượt đã nộp"));
        assertNull(sum.get("Điểm trung bình (thang 10)"));
        assertNull(sum.get("Điểm cao nhất (thang 10)"));
        assertNull(sum.get("Điểm thấp nhất (thang 10)"));
    }

    @Test
    void buildsSafeAsciiFileNameWithVietnameseSlugAndDate() {
        LocalDate date = LocalDate.of(2026, 11, 29);
        assertEquals("bang-diem-de-giua-ki-i-toan-8-2026-11-29.xlsx",
                ScoreboardXlsxWriter.fileName("Đề giữa kì I – Toán 8!", "CODE123456", date));
        assertEquals("bang-diem-code123456-2026-11-29.xlsx",
                ScoreboardXlsxWriter.fileName("!!!///\"\"\r\n", "CODE123456", date));
        String longTitle = "Đề kiểm tra rất dài ".repeat(10);
        String name = ScoreboardXlsxWriter.fileName(longTitle, "CODE123456", date);
        assertTrue(name.matches("bang-diem-[a-z0-9-]+-2026-11-29\\.xlsx"), name);
        assertTrue(name.length() <= 90, name);
    }
}
