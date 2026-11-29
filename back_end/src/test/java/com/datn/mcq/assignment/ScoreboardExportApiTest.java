package com.datn.mcq.assignment;

import com.datn.mcq.config.AuthTestSupport;
import com.datn.mcq.config.TestSafetyConfiguration;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletResponse;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Kiểm thử xuất bảng điểm bài giao ra file .xlsx (sheet 1 "Bảng điểm" thuần bảng, sheet 2 "Tổng kết", bộ lọc lớp &
 * trạng thái, quyền truy cập 404/403/401, thoát công thức, ký tự XML đặc biệt, tiếng Việt, bài 0 lượt, không log tên).
 */
@SpringBootTest
@Import(TestSafetyConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class ScoreboardExportApiTest extends AssignmentTestBase {

    private static final String XLSX_MIME =
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
    private static final String SPREADSHEET_NS =
            "http://schemas.openxmlformats.org/spreadsheetml/2006/main";

    private String exportUrl(int assignmentId) {
        return base() + "/" + assignmentId + "/scoreboard/export";
    }

    private String startNameToken(String code, String classLabel, String name) throws Exception {
        return json(startName(code, classLabel, name).andExpect(status().isCreated())).get("attemptToken").asText();
    }

    private String startNameConfirmedToken(String code, String classLabel, String name) throws Exception {
        return json(startNameConfirmed(code, classLabel, name).andExpect(status().isCreated()))
                .get("attemptToken").asText();
    }

    /** Bài làm đúng hết: 2 MCQ (0.5) + 4 ý TF (1.0) + 1 SA (0.5) = 2.0 / 2.0 → 10.00 thang 10. */
    private String perfectAnswers() {
        return "[{\"slotId\": " + mcqSlot1 + ", \"choice\": \"B\"},"
                + " {\"slotId\": " + mcqSlot2 + ", \"choice\": \"B\"},"
                + " {\"slotId\": " + tfSlot + ", \"tf\": {\"a\": \"T\", \"b\": \"F\", \"c\": \"F\", \"d\": \"T\"}},"
                + " {\"slotId\": " + saSlot + ", \"text\": \"2,5\"}]";
    }

    /** Bài làm chỉ đúng 1 MCQ: 0.25 / 2.0 → 1.25 thang 10. */
    private String lowAnswers() {
        return "[{\"slotId\": " + mcqSlot1 + ", \"choice\": \"B\"}]";
    }

    private ParsedXlsx parseXlsx(byte[] bytes) throws Exception {
        Map<String, byte[]> entries = new HashMap<>();
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                entries.put(entry.getName(), zis.readAllBytes());
            }
        }
        assertTrue(entries.containsKey("[Content_Types].xml"));
        assertTrue(entries.containsKey("_rels/.rels"));
        assertTrue(entries.containsKey("xl/workbook.xml"));
        assertTrue(entries.containsKey("xl/_rels/workbook.xml.rels"));
        assertTrue(entries.containsKey("xl/styles.xml"));
        assertTrue(entries.containsKey("xl/worksheets/sheet1.xml"));
        assertTrue(entries.containsKey("xl/worksheets/sheet2.xml"));

        Document workbook = parseXml(entries.get("xl/workbook.xml"));
        Document sheet1 = parseXml(entries.get("xl/worksheets/sheet1.xml"));
        Document sheet2 = parseXml(entries.get("xl/worksheets/sheet2.xml"));
        return new ParsedXlsx(workbook, sheet1, sheet2);
    }

    private Document parseXml(byte[] xmlBytes) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        DocumentBuilder builder = factory.newDocumentBuilder();
        return builder.parse(new ByteArrayInputStream(xmlBytes));
    }

    private record CellData(String ref, String type, String value) {}

    private record ParsedXlsx(Document workbook, Document sheet1, Document sheet2) {
        List<String> sheetNames() {
            NodeList list = workbook.getElementsByTagNameNS(SPREADSHEET_NS, "sheet");
            List<String> names = new ArrayList<>();
            for (int i = 0; i < list.getLength(); i++) {
                names.add(((Element) list.item(i)).getAttribute("name"));
            }
            return names;
        }

        List<List<CellData>> rows(Document sheet) {
            NodeList rowNodes = sheet.getElementsByTagNameNS(SPREADSHEET_NS, "row");
            List<List<CellData>> out = new ArrayList<>();
            for (int i = 0; i < rowNodes.getLength(); i++) {
                Element rowEl = (Element) rowNodes.item(i);
                NodeList cellNodes = rowEl.getElementsByTagNameNS(SPREADSHEET_NS, "c");
                List<CellData> row = new ArrayList<>();
                for (int j = 0; j < cellNodes.getLength(); j++) {
                    Element c = (Element) cellNodes.item(j);
                    String type = c.getAttribute("t");
                    String value = null;
                    if ("inlineStr".equals(type)) {
                        NodeList ts = c.getElementsByTagNameNS(SPREADSHEET_NS, "t");
                        if (ts.getLength() > 0) {
                            value = ts.item(0).getTextContent();
                        }
                    } else {
                        NodeList vs = c.getElementsByTagNameNS(SPREADSHEET_NS, "v");
                        if (vs.getLength() > 0) {
                            value = vs.item(0).getTextContent();
                        }
                    }
                    row.add(new CellData(c.getAttribute("r"), type, value));
                }
                out.add(row);
            }
            return out;
        }

        Map<String, CellData> summaryMap() {
            Map<String, CellData> map = new LinkedHashMap<>();
            List<List<CellData>> rows = rows(sheet2);
            for (int i = 1; i < rows.size(); i++) {
                List<CellData> r = rows.get(i);
                if (r.size() >= 2 && r.get(0).value() != null) {
                    map.put(r.get(0).value(), r.get(1));
                }
            }
            return map;
        }
    }

    // ---------- Chế độ họ tên: cấu trúc 2 sheet, cột, công thức điểm, sắp xếp, tổng kết ----------

    @Test
    void exportNameModeWritesPureTableSheetAndSummarySheetWithExactScores() throws Exception {
        JsonNode a = assignMode(NAME, true, false);
        int id = a.get("assignmentId").asInt();
        String code = a.get("publicCode").asText();

        String tAn = startNameToken(code, "8A1", "Nguyễn Văn An");
        String tBinh = startNameToken(code, "8A2", "Trần Đỗ Bình");
        String tChi = startNameToken(code, "8A1", "Phạm Thị Chi");
        String tExpired = startNameToken(code, "8A1", "Lê Hoàng Dũng");
        // Tạo lượt trùng rồi xóa đi: lượt đã xóa không xuất hiện và không còn cờ trùng.
        String tDup = startNameConfirmedToken(code, "8A1", "Nguyễn Văn An");
        int dupId = count("SELECT id FROM assignment_attempt WHERE token_hash = ?", AuthTestSupport.sha256Hex(tDup));
        asTeacher(delete(base() + "/" + id + "/attempts/" + dupId)).andExpect(status().isNoContent());

        // Chỉnh started_at để kiểm tra thời gian làm bài cố định, không phụ thuộc độ trễ test.
        submit(tAn, sampleAnswers()).andExpect(status().isOk());      // 1.0 / 2.0 → 5.00; đúng 1+2+1=4 / 2+4+1=7
        submit(tBinh, perfectAnswers()).andExpect(status().isOk());   // 2.0 / 2.0 → 10.00; đúng 7/7
        jdbc.update("UPDATE assignment_attempt SET started_at = submitted_at - interval '12 minutes 35 seconds'"
                + " WHERE token_hash = ?", AuthTestSupport.sha256Hex(tAn));
        jdbc.update("UPDATE assignment_attempt SET deadline_at = now() - interval '10 minutes'"
                + " WHERE token_hash = ?", AuthTestSupport.sha256Hex(tExpired));
        // tChi vẫn đang làm (in_progress)

        MockHttpServletResponse res = asTeacher(get(exportUrl(id)))
                .andExpect(status().isOk())
                .andReturn().getResponse();

        assertEquals(XLSX_MIME, res.getContentType());
        String cacheControl = res.getHeader(HttpHeaders.CACHE_CONTROL);
        assertNotNull(cacheControl);
        assertTrue(cacheControl.contains("no-store"), cacheControl);

        String disposition = res.getHeader(HttpHeaders.CONTENT_DISPOSITION);
        assertNotNull(disposition);
        String today = LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh")).toString();
        assertTrue(disposition.contains("attachment"), disposition);
        assertTrue(disposition.contains("bang-diem-de-giua-ki-i-" + today + ".xlsx"), disposition);

        ParsedXlsx xlsx = parseXlsx(res.getContentAsByteArray());
        assertEquals(List.of("Bảng điểm", "Tổng kết"), xlsx.sheetNames());

        // Sheet 1: bảng thuần, dòng 1 là tiêu đề cột, có autofilter, cố định dòng đầu, độ rộng cột.
        NodeList panes = xlsx.sheet1().getElementsByTagNameNS(SPREADSHEET_NS, "pane");
        assertEquals(1, panes.getLength());
        Element pane = (Element) panes.item(0);
        assertEquals("1", pane.getAttribute("ySplit"));
        assertEquals("frozen", pane.getAttribute("state"));

        NodeList autoFilters = xlsx.sheet1().getElementsByTagNameNS(SPREADSHEET_NS, "autoFilter");
        assertEquals(1, autoFilters.getLength());
        assertEquals("A1:J5", ((Element) autoFilters.item(0)).getAttribute("ref"));
        assertTrue(xlsx.sheet1().getElementsByTagNameNS(SPREADSHEET_NS, "col").getLength() >= 10);

        List<List<CellData>> rows = xlsx.rows(xlsx.sheet1());
        assertEquals(5, rows.size(), "1 dòng tiêu đề + 4 lượt còn lại (lượt đã xóa không xuất hiện)");
        assertEquals(List.of("#", "Lớp", "Họ và tên", "Điểm (thang 10)", "Điểm gốc", "Số câu/ý đúng",
                        "Thời điểm nộp", "Thời gian làm", "Trạng thái", "Ghi chú"),
                rows.get(0).stream().map(CellData::value).toList());

        // Thứ tự: 8A1 (An, Chi, Dũng) rồi 8A2 (Bình) theo lớp rồi tên tiếng Việt.
        List<CellData> rAn = rows.get(1);
        assertEquals("n", rAn.get(0).type());
        assertEquals("1", rAn.get(0).value());
        assertEquals("8A1", rAn.get(1).value());
        assertEquals("Nguyễn Văn An", rAn.get(2).value());
        assertEquals("n", rAn.get(3).type(), "Điểm thang 10 phải là ô số");
        assertEquals("5.00", rAn.get(3).value());
        assertEquals("n", rAn.get(4).type(), "Điểm gốc phải là ô số");
        assertEquals("1.00", rAn.get(4).value());
        assertEquals("4/7", rAn.get(5).value());
        assertNotNull(rAn.get(6).value());
        assertEquals("12:35", rAn.get(7).value());
        assertEquals("Đã nộp", rAn.get(8).value());
        assertNull(rAn.get(9).value(), "Lượt trùng đã xóa nên không còn ghi chú trùng");

        List<CellData> rChi = rows.get(2);
        assertEquals("Phạm Thị Chi", rChi.get(2).value());
        assertNull(rChi.get(3).value());
        assertEquals("Đang làm", rChi.get(8).value());

        List<CellData> rDung = rows.get(3);
        assertEquals("Lê Hoàng Dũng", rDung.get(2).value());
        assertNull(rDung.get(3).value());
        assertEquals("Hết giờ, chưa nộp", rDung.get(8).value());

        List<CellData> rBinh = rows.get(4);
        assertEquals("8A2", rBinh.get(1).value());
        assertEquals("Trần Đỗ Bình", rBinh.get(2).value());
        assertEquals("10.00", rBinh.get(3).value());
        assertEquals("7/7", rBinh.get(5).value());

        // Sheet 2: Tổng kết
        Map<String, CellData> summary = xlsx.summaryMap();
        assertEquals("Đề giữa kì I", summary.get("Tên bài giao").value());
        assertEquals(code, summary.get("Mã bài").value());
        assertNotNull(summary.get("Ngày xuất").value());
        assertEquals("Tất cả", summary.get("Lọc theo lớp").value());
        assertEquals("Tất cả", summary.get("Lọc theo trạng thái").value());
        assertEquals("4", summary.get("Tổng số lượt").value());
        assertEquals("2", summary.get("Số lượt đã nộp").value());
        assertEquals("0", summary.get("Số lượt trùng").value());
        assertEquals("n", summary.get("Điểm trung bình (thang 10)").type());
        assertEquals("7.50", summary.get("Điểm trung bình (thang 10)").value());
        assertEquals("10.00", summary.get("Điểm cao nhất (thang 10)").value());
        assertEquals("5.00", summary.get("Điểm thấp nhất (thang 10)").value());
        String note = summary.get("Ghi chú").value();
        assertNotNull(note);
        assertTrue(note.contains("trùng"), note);
        assertTrue(note.contains("Phần II"), note);
    }

    // ---------- Chế độ số thứ tự ----------

    @Test
    void exportSeatModeUsesSeatNumberColumnInsteadOfStudentName() throws Exception {
        JsonNode a = assignMode(SEAT, true, false);
        int id = a.get("assignmentId").asInt();
        String code = a.get("publicCode").asText();

        String s5 = startToken(code, "8A1", 5);
        submit(s5, lowAnswers()).andExpect(status().isOk()); // 0.25 / 2.0 → 1.25

        ParsedXlsx xlsx = parseXlsx(asTeacher(get(exportUrl(id)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
        List<List<CellData>> rows = xlsx.rows(xlsx.sheet1());
        assertEquals("#", rows.get(0).get(0).value());
        assertEquals("Số thứ tự", rows.get(0).get(2).value());
        assertEquals("n", rows.get(1).get(2).type());
        assertEquals("5", rows.get(1).get(2).value());
        assertEquals("1.25", rows.get(1).get(3).value());
        assertEquals("1/7", rows.get(1).get(5).value());
    }

    // ---------- Bộ lọc lớp & trạng thái + cờ trùng tính trước khi lọc ----------

    @Test
    void filtersByClassAndStatePreserveDuplicateFlagAndValidateParams() throws Exception {
        JsonNode a = assignMode(NAME, true, false);
        int id = a.get("assignmentId").asInt();
        String code = a.get("publicCode").asText();

        // 8A1: An nộp (trùng với lượt đang làm cùng tên), Lan quá hạn
        String an1 = startNameToken(code, "8A1", "Nguyễn Văn An");
        submit(an1, sampleAnswers()).andExpect(status().isOk()); // 5.00
        startNameConfirmedToken(code, "8A1", "nguyễn văn an");   // đang làm → tạo cặp trùng với an1
        String lan = startNameToken(code, "8A1", "Phạm Thị Lan");
        jdbc.update("UPDATE assignment_attempt SET deadline_at = now() - interval '10 minutes'"
                + " WHERE token_hash = ?", AuthTestSupport.sha256Hex(lan));
        // 8A2: Bình nộp
        String binh = startNameToken(code, "8A2", "Trần Bình");
        submit(binh, perfectAnswers()).andExpect(status().isOk()); // 10.00

        // Lọc 1 lớp (8A1) + chỉ đã nộp: còn đúng 1 dòng An, vẫn giữ cờ "Trùng tên"!
        ParsedXlsx only8A1Submitted = parseXlsx(asTeacher(get(exportUrl(id))
                .param("classLabel", "8a1")
                .param("state", "submitted"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
        List<List<CellData>> rows1 = only8A1Submitted.rows(only8A1Submitted.sheet1());
        assertEquals(2, rows1.size());
        assertEquals("Nguyễn Văn An", rows1.get(1).get(2).value());
        assertEquals("Trùng tên", rows1.get(1).get(9).value(), "Cờ trùng phải tính trên toàn bộ lượt trước khi lọc");
        Map<String, CellData> sum1 = only8A1Submitted.summaryMap();
        assertEquals("8A1", sum1.get("Lọc theo lớp").value());
        assertEquals("Đã nộp", sum1.get("Lọc theo trạng thái").value());
        assertEquals("1", sum1.get("Tổng số lượt").value());
        assertEquals("1", sum1.get("Số lượt trùng").value());
        assertEquals("5.00", sum1.get("Điểm trung bình (thang 10)").value());

        // Lọc nhiều lớp (8A1, 8A2) + trạng thái in_progress, expired
        ParsedXlsx unfinished = parseXlsx(asTeacher(get(exportUrl(id))
                .param("classLabel", "8A1", "8A2")
                .param("state", "in_progress", "expired"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
        List<List<CellData>> rows2 = unfinished.rows(unfinished.sheet1());
        assertEquals(3, rows2.size()); // ng.v.an (in_progress) + Lan (expired)
        Map<String, CellData> sum2 = unfinished.summaryMap();
        assertEquals("2", sum2.get("Tổng số lượt").value());
        assertEquals("0", sum2.get("Số lượt đã nộp").value());
        assertNull(sum2.get("Điểm trung bình (thang 10)").value());

        // Tham số sai → 400 INVALID_REQUEST
        asTeacher(get(exportUrl(id)).param("classLabel", "9A9"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        asTeacher(get(exportUrl(id)).param("state", "unknown"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    // ---------- Quyền truy cập & không log họ tên ----------

    @Test
    void enforcesOwnershipAndNeverLogsStudentNames(CapturedOutput output) throws Exception {
        JsonNode a = assignMode(NAME, true, false);
        int id = a.get("assignmentId").asInt();
        String code = a.get("publicCode").asText();
        String tok = startNameToken(code, "8A1", "Đinh BíMậtXyz");
        submit(tok, sampleAnswers()).andExpect(status().isOk());

        // Giáo viên khác (qua đề của A và qua đề của chính B) → 404
        int matrixOfB = insert("INSERT INTO exam_matrix (name, subject_id, created_by) VALUES ('M B', ?, ?)",
                subject, otherTeacher);
        int examOfB = insert("INSERT INTO exam (exam_code, title, subject_id, created_by, mode, matrix_id)"
                + " VALUES ('GB2', 'Đề B', ?, ?, 'teacher', ?)", subject, otherTeacher, matrixOfB);
        asUser(otherTeacher, get(exportUrl(id))).andExpect(status().isNotFound());
        asUser(otherTeacher, get("/api/exams/" + examOfB + "/assignments/" + id + "/scoreboard/export"))
                .andExpect(status().isNotFound());

        // ADMIN → 403; chưa đăng nhập → 401
        mockMvc.perform(get(exportUrl(id)).with(AuthTestSupport.admin(admin)))
                .andExpect(status().isForbidden());
        mockMvc.perform(get(exportUrl(id)))
                .andExpect(status().isUnauthorized());

        // Chủ bài xuất thành công
        asTeacher(get(exportUrl(id))).andExpect(status().isOk());

        assertFalse(output.getAll().contains("BíMậtXyz"), "Họ tên học sinh không được ghi vào log");
    }

    // ---------- Thoát công thức & ký tự XML đặc biệt ----------

    @Test
    void escapesFormulaInjectionAndXmlSpecialCharacters() throws Exception {
        // Cập nhật tên bài chứa ký tự XML đặc biệt
        JsonNode a = assignMode(NAME, true, false);
        int id = a.get("assignmentId").asInt();
        String code = a.get("publicCode").asText();
        jdbc.update("UPDATE exam_assignment SET title = ? WHERE id = ?", "Đề A & B <C> \"D\" 'E'", id);

        startNameToken(code, "8A1", "=cmd|' /C calc'!A0");
        startNameToken(code, "8A1", "+1+1");
        startNameToken(code, "8A1", "-2+3");
        startNameToken(code, "8A1", "@SUM(A1:A2)");
        startNameToken(code, "8A1", "Trần <A & B> \"C\" 'D'");

        byte[] bytes = asTeacher(get(exportUrl(id)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        ParsedXlsx xlsx = parseXlsx(bytes);

        // Không bao giờ có thẻ công thức <f>
        assertEquals(0, xlsx.sheet1().getElementsByTagNameNS(SPREADSHEET_NS, "f").getLength());
        assertEquals(0, xlsx.sheet2().getElementsByTagNameNS(SPREADSHEET_NS, "f").getLength());

        List<String> names = xlsx.rows(xlsx.sheet1()).stream().skip(1).map(r -> r.get(2).value()).toList();
        assertTrue(names.contains("'=cmd|' /C calc'!A0"), names.toString());
        assertTrue(names.contains("'+1+1"), names.toString());
        assertTrue(names.contains("'-2+3"), names.toString());
        assertTrue(names.contains("'@SUM(A1:A2)"), names.toString());
        assertTrue(names.contains("Trần <A & B> \"C\" 'D'"), names.toString());
        assertEquals("Đề A & B <C> \"D\" 'E'", xlsx.summaryMap().get("Tên bài giao").value());
    }

    // ---------- Bài chưa có lượt nộp (0 lượt) ----------

    @Test
    void exportWithZeroAttemptsProducesValidWorkbookWithBlankStats() throws Exception {
        JsonNode a = assignMode(NAME, true, false);
        int id = a.get("assignmentId").asInt();

        ParsedXlsx xlsx = parseXlsx(asTeacher(get(exportUrl(id)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());

        List<List<CellData>> rows = xlsx.rows(xlsx.sheet1());
        assertEquals(1, rows.size(), "Chỉ có dòng tiêu đề cột");
        Map<String, CellData> summary = xlsx.summaryMap();
        assertEquals("0", summary.get("Tổng số lượt").value());
        assertEquals("0", summary.get("Số lượt đã nộp").value());
        assertEquals("0", summary.get("Số lượt trùng").value());
        assertNull(summary.get("Điểm trung bình (thang 10)").value());
        assertNull(summary.get("Điểm cao nhất (thang 10)").value());
        assertNull(summary.get("Điểm thấp nhất (thang 10)").value());
    }
}
