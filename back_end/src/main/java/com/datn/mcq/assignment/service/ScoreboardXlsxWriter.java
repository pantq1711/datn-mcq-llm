package com.datn.mcq.assignment.service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Ghi bảng điểm bài giao ra file {@code .xlsx} (OOXML SpreadsheetML) bằng JDK chuẩn ({@link ZipOutputStream}), không thêm
 * thư viện ngoài.
 *
 * <ul>
 *   <li>Sheet 1 ({@code Bảng điểm}): bảng thuần (tiêu đề cột ở dòng 1, autofilter, cố định dòng đầu, độ rộng cột, điểm là
 *       ô số) để giáo viên lọc/sắp xếp/tính toán trực tiếp mà không lẫn khối tiêu đề hay dòng tổng kết.</li>
 *   <li>Sheet 2 ({@code Tổng kết}): thông tin bài giao, bộ lọc đã áp dụng, số lượt, điểm TB/cao nhất/thấp nhất (thang 10)
 *       và ghi chú quy ước đếm câu/ý, lượt trùng.</li>
 *   <li>Bảo mật &amp; XML 1.0: loại ký tự điều khiển không hợp lệ trong XML 1.0, thoát ký tự XML ({@code & < > " '}), thoát
 *       công thức Excel (ô văn bản bắt đầu bằng {@code = + - @ \t \r}, kể cả sau khoảng trắng đầu, thêm tiền tố {@code '})
 *       và không bao giờ ghi thẻ {@code <f>}.</li>
 * </ul>
 */
final class ScoreboardXlsxWriter {

    private static final DateTimeFormatter SUBMITTED_FMT = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss");
    private static final DateTimeFormatter EXPORTED_FMT = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");
    private static final int MAX_SLUG_LENGTH = 55;

    private static final String SUMMARY_NOTE =
            "Lượt trùng được tính trong thống kê trên (khác với tab Phân tích câu loại lượt trùng). "
                    + "Cột Số câu/ý đúng: Phần I và Phần III đếm theo câu, Phần II (Đúng/Sai) đếm theo ý.";

    private ScoreboardXlsxWriter() {}

    record Meta(String title, String publicCode, boolean nameMode, int questionCount, BigDecimal maxScore,
                LocalDateTime exportedAt, List<String> filteredClasses, List<String> filteredStates) {}

    record Row(String classLabel, Integer seatNo, String studentName, BigDecimal score10, BigDecimal score,
               Integer correct, Integer total, LocalDateTime startedAt, LocalDateTime submittedAt, String state,
               boolean duplicate) {}

    static byte[] write(Meta meta, List<Row> rows) {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(8192);
        try (ZipOutputStream zip = new ZipOutputStream(baos, StandardCharsets.UTF_8)) {
            writeEntry(zip, "[Content_Types].xml", contentTypesXml());
            writeEntry(zip, "_rels/.rels", rootRelsXml());
            writeEntry(zip, "xl/workbook.xml", workbookXml());
            writeEntry(zip, "xl/_rels/workbook.xml.rels", workbookRelsXml());
            writeEntry(zip, "xl/styles.xml", stylesXml());
            writeEntry(zip, "xl/worksheets/sheet1.xml", scoreboardSheetXml(meta, rows));
            writeEntry(zip, "xl/worksheets/sheet2.xml", summarySheetXml(meta, rows));
        } catch (IOException e) {
            throw new UncheckedIOException("Không tạo được file bảng điểm .xlsx", e);
        }
        return baos.toByteArray();
    }

    /** Tên file ASCII an toàn: {@code bang-diem-<slug>-YYYY-MM-DD.xlsx}. */
    static String fileName(String title, String publicCode, LocalDate date) {
        String slug = toAsciiSlug(title);
        if (slug.isEmpty()) {
            slug = toAsciiSlug(publicCode);
        }
        if (slug.isEmpty()) {
            slug = "bai-giao";
        }
        return "bang-diem-" + slug + "-" + date + ".xlsx";
    }

    private static String toAsciiSlug(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String replaced = raw.replace('đ', 'd').replace('Đ', 'D');
        String decomposed = Normalizer.normalize(replaced, Normalizer.Form.NFD)
                .replaceAll("\\p{InCombiningDiacriticalMarks}+", "")
                .toLowerCase(Locale.ROOT);
        String slug = decomposed.replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        if (slug.length() > MAX_SLUG_LENGTH) {
            slug = slug.substring(0, MAX_SLUG_LENGTH).replaceAll("-+$", "");
        }
        return slug;
    }

    /** Loại ký tự điều khiển không hợp lệ trong XML 1.0 (và surrogate lẻ). */
    static String stripInvalidXmlChars(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); ) {
            int cp = raw.codePointAt(i);
            i += Character.charCount(cp);
            if (isValidXml10CodePoint(cp)) {
                out.appendCodePoint(cp);
            }
        }
        return out.toString();
    }

    private static boolean isValidXml10CodePoint(int cp) {
        return cp == 0x9 || cp == 0xA || cp == 0xD
                || (cp >= 0x20 && cp <= 0xD7FF)
                || (cp >= 0xE000 && cp <= 0xFFFD)
                || (cp >= 0x10000 && cp <= 0x10FFFF);
    }

    /** Chống chèn công thức (Excel/CSV injection) sau khi đã loại ký tự điều khiển XML không hợp lệ. */
    static String sanitizeFormulaCell(String raw) {
        String clean = stripInvalidXmlChars(raw);
        if (clean.isEmpty()) {
            return "";
        }
        char first = clean.charAt(0);
        if (first == '=' || first == '+' || first == '-' || first == '@' || first == '\t' || first == '\r') {
            return "'" + clean;
        }
        int idx = 0;
        while (idx < clean.length() && Character.isWhitespace(clean.charAt(idx))) {
            idx++;
        }
        if (idx < clean.length()) {
            char lead = clean.charAt(idx);
            if (lead == '=' || lead == '+' || lead == '-' || lead == '@') {
                return "'" + clean;
            }
        }
        return clean;
    }

    static String formatDuration(LocalDateTime startedAt, LocalDateTime submittedAt) {
        if (startedAt == null || submittedAt == null) {
            return null;
        }
        long totalSeconds = Math.max(0L, Duration.between(startedAt, submittedAt).toSeconds());
        long hours = totalSeconds / 3600;
        long minutes = (totalSeconds % 3600) / 60;
        long seconds = totalSeconds % 60;
        if (hours > 0) {
            return String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds);
        }
        return String.format(Locale.ROOT, "%02d:%02d", minutes, seconds);
    }

    static String stateLabel(String state) {
        if (AttemptRules.SUBMITTED.equals(state)) {
            return "Đã nộp";
        }
        if (AttemptRules.IN_PROGRESS.equals(state)) {
            return "Đang làm";
        }
        if (AttemptRules.EXPIRED.equals(state)) {
            return "Hết giờ, chưa nộp";
        }
        return state == null ? "" : state;
    }

    // ---------- Sheet 1: Bảng điểm (bảng thuần) ----------

    private static String scoreboardSheetXml(Meta meta, List<Row> rows) {
        StringBuilder sb = new StringBuilder(4096);
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>");
        sb.append("<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\">");
        sb.append("<sheetViews><sheetView tabSelected=\"1\" workbookViewId=\"0\">");
        sb.append("<pane ySplit=\"1\" topLeftCell=\"A2\" activePane=\"bottomLeft\" state=\"frozen\"/>");
        sb.append("</sheetView></sheetViews>");
        sb.append("<cols>");
        appendCol(sb, 1, 6);
        appendCol(sb, 2, 10);
        appendCol(sb, 3, meta.nameMode() ? 28 : 12);
        appendCol(sb, 4, 20);
        appendCol(sb, 5, 16);
        appendCol(sb, 6, 19);
        appendCol(sb, 7, 24);
        appendCol(sb, 8, 19);
        appendCol(sb, 9, 18);
        appendCol(sb, 10, 14);
        sb.append("</cols>");
        sb.append("<sheetData>");

        // Dòng 1: tiêu đề cột
        String[] headers = {
                "#", "Lớp", meta.nameMode() ? "Họ và tên" : "Số thứ tự",
                "Điểm (thang 10)", "Điểm gốc", "Số câu/ý đúng",
                "Thời điểm nộp", "Thời gian làm", "Trạng thái", "Ghi chú"
        };
        sb.append("<row r=\"1\">");
        for (int c = 0; c < headers.length; c++) {
            appendTextCell(sb, colRef(c, 1), 1, headers[c]);
        }
        sb.append("</row>");

        // Dòng 2..N+1: dữ liệu lượt làm
        for (int i = 0; i < rows.size(); i++) {
            int r = i + 2;
            Row row = rows.get(i);
            sb.append("<row r=\"").append(r).append("\">");
            appendIntCell(sb, colRef(0, r), 3, i + 1);
            appendTextCell(sb, colRef(1, r), 6, row.classLabel());
            if (meta.nameMode()) {
                appendTextCell(sb, colRef(2, r), 2, row.studentName());
            } else {
                appendIntCell(sb, colRef(2, r), 3, row.seatNo());
            }
            appendDecimalCell(sb, colRef(3, r), 4, row.score10());
            appendDecimalCell(sb, colRef(4, r), 4, row.score());
            String correctText = (row.correct() != null && row.total() != null)
                    ? row.correct() + "/" + row.total() : null;
            appendTextCell(sb, colRef(5, r), 6, correctText);
            String submittedText = row.submittedAt() == null ? null : SUBMITTED_FMT.format(row.submittedAt());
            appendTextCell(sb, colRef(6, r), 6, submittedText);
            appendTextCell(sb, colRef(7, r), 6, formatDuration(row.startedAt(), row.submittedAt()));
            appendTextCell(sb, colRef(8, r), 2, stateLabel(row.state()));
            String note = row.duplicate() ? (meta.nameMode() ? "Trùng tên" : "Trùng STT") : null;
            appendTextCell(sb, colRef(9, r), 2, note);
            sb.append("</row>");
        }

        sb.append("</sheetData>");
        int lastRow = rows.size() + 1;
        sb.append("<autoFilter ref=\"A1:J").append(lastRow).append("\"/>");
        sb.append("</worksheet>");
        return sb.toString();
    }

    // ---------- Sheet 2: Tổng kết ----------

    private static String summarySheetXml(Meta meta, List<Row> rows) {
        int totalCount = rows.size();
        int submittedCount = 0;
        int duplicateCount = 0;
        BigDecimal sum10 = BigDecimal.ZERO;
        BigDecimal max10 = null;
        BigDecimal min10 = null;
        for (Row row : rows) {
            if (row.duplicate()) {
                duplicateCount++;
            }
            if (row.score10() != null) {
                submittedCount++;
                sum10 = sum10.add(row.score10());
                if (max10 == null || row.score10().compareTo(max10) > 0) {
                    max10 = row.score10();
                }
                if (min10 == null || row.score10().compareTo(min10) < 0) {
                    min10 = row.score10();
                }
            }
        }
        BigDecimal avg10 = submittedCount == 0 ? null
                : sum10.divide(BigDecimal.valueOf(submittedCount), 2, RoundingMode.HALF_UP);

        String classFilterText = meta.filteredClasses() == null || meta.filteredClasses().isEmpty()
                ? "Tất cả" : String.join(", ", meta.filteredClasses());
        String stateFilterText = meta.filteredStates() == null || meta.filteredStates().isEmpty()
                ? "Tất cả"
                : meta.filteredStates().stream().map(ScoreboardXlsxWriter::stateLabel).collect(Collectors.joining(", "));
        String maxScoreText = meta.maxScore() == null ? "0" : meta.maxScore().stripTrailingZeros().toPlainString();

        StringBuilder sb = new StringBuilder(2048);
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>");
        sb.append("<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\">");
        sb.append("<sheetViews><sheetView workbookViewId=\"0\"/></sheetViews>");
        sb.append("<cols>");
        appendCol(sb, 1, 30);
        appendCol(sb, 2, 60);
        sb.append("</cols>");
        sb.append("<sheetData>");

        int r = 1;
        sb.append("<row r=\"").append(r).append("\">");
        appendTextCell(sb, "A" + r, 1, "Mục");
        appendTextCell(sb, "B" + r, 1, "Giá trị");
        sb.append("</row>");

        r = appendSummaryText(sb, ++r, "Tên bài giao", meta.title());
        r = appendSummaryText(sb, ++r, "Mã bài", meta.publicCode());
        r = appendSummaryText(sb, ++r, "Chế độ định danh", meta.nameMode() ? "Họ và tên" : "Số thứ tự");
        r = appendSummaryText(sb, ++r, "Số câu / Điểm tối đa gốc", meta.questionCount() + " câu / " + maxScoreText + " điểm");
        r = appendSummaryText(sb, ++r, "Ngày xuất", EXPORTED_FMT.format(meta.exportedAt()));
        r = appendSummaryText(sb, ++r, "Lọc theo lớp", classFilterText);
        r = appendSummaryText(sb, ++r, "Lọc theo trạng thái", stateFilterText);
        r = appendSummaryInt(sb, ++r, "Tổng số lượt", totalCount);
        r = appendSummaryInt(sb, ++r, "Số lượt đã nộp", submittedCount);
        r = appendSummaryInt(sb, ++r, "Số lượt trùng", duplicateCount);
        r = appendSummaryDecimal(sb, ++r, "Điểm trung bình (thang 10)", avg10);
        r = appendSummaryDecimal(sb, ++r, "Điểm cao nhất (thang 10)", max10);
        r = appendSummaryDecimal(sb, ++r, "Điểm thấp nhất (thang 10)", min10);
        r++;
        sb.append("<row r=\"").append(r).append("\">");
        appendTextCell(sb, "A" + r, 5, "Ghi chú");
        appendTextCell(sb, "B" + r, 7, SUMMARY_NOTE);
        sb.append("</row>");

        sb.append("</sheetData>");
        sb.append("</worksheet>");
        return sb.toString();
    }

    private static int appendSummaryText(StringBuilder sb, int r, String label, String value) {
        sb.append("<row r=\"").append(r).append("\">");
        appendTextCell(sb, "A" + r, 5, label);
        appendTextCell(sb, "B" + r, 2, value);
        sb.append("</row>");
        return r;
    }

    private static int appendSummaryInt(StringBuilder sb, int r, String label, int value) {
        sb.append("<row r=\"").append(r).append("\">");
        appendTextCell(sb, "A" + r, 5, label);
        appendIntCell(sb, "B" + r, 3, value);
        sb.append("</row>");
        return r;
    }

    private static int appendSummaryDecimal(StringBuilder sb, int r, String label, BigDecimal value) {
        sb.append("<row r=\"").append(r).append("\">");
        appendTextCell(sb, "A" + r, 5, label);
        appendDecimalCell(sb, "B" + r, 4, value);
        sb.append("</row>");
        return r;
    }

    // ---------- XML cell helpers ----------

    private static void appendCol(StringBuilder sb, int index, int width) {
        sb.append("<col min=\"").append(index).append("\" max=\"").append(index)
                .append("\" width=\"").append(width).append("\" customWidth=\"1\"/>");
    }

    private static String colRef(int colIndexZeroBased, int rowOneBased) {
        return (char) ('A' + colIndexZeroBased) + Integer.toString(rowOneBased);
    }

    private static void appendTextCell(StringBuilder sb, String ref, int style, String value) {
        if (value == null) {
            sb.append("<c r=\"").append(ref).append("\" s=\"").append(style).append("\"/>");
            return;
        }
        String safe = sanitizeFormulaCell(value);
        if (safe.isEmpty()) {
            sb.append("<c r=\"").append(ref).append("\" s=\"").append(style).append("\"/>");
            return;
        }
        sb.append("<c r=\"").append(ref).append("\" s=\"").append(style)
                .append("\" t=\"inlineStr\"><is><t xml:space=\"preserve\">");
        appendEscapedXml(sb, safe);
        sb.append("</t></is></c>");
    }

    private static void appendIntCell(StringBuilder sb, String ref, int style, Integer value) {
        if (value == null) {
            sb.append("<c r=\"").append(ref).append("\" s=\"").append(style).append("\"/>");
            return;
        }
        sb.append("<c r=\"").append(ref).append("\" s=\"").append(style)
                .append("\" t=\"n\"><v>").append(value).append("</v></c>");
    }

    private static void appendDecimalCell(StringBuilder sb, String ref, int style, BigDecimal value) {
        if (value == null) {
            sb.append("<c r=\"").append(ref).append("\" s=\"").append(style).append("\"/>");
            return;
        }
        sb.append("<c r=\"").append(ref).append("\" s=\"").append(style)
                .append("\" t=\"n\"><v>").append(value.setScale(2, RoundingMode.HALF_UP).toPlainString())
                .append("</v></c>");
    }

    private static void appendEscapedXml(StringBuilder sb, String s) {
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            switch (ch) {
                case '&' -> sb.append("&amp;");
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                case '"' -> sb.append("&quot;");
                case '\'' -> sb.append("&apos;");
                default -> sb.append(ch);
            }
        }
    }

    // ---------- OOXML package files ----------

    private static void writeEntry(ZipOutputStream zip, String name, String xml) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(xml.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    private static String contentTypesXml() {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                + "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">"
                + "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>"
                + "<Default Extension=\"xml\" ContentType=\"application/xml\"/>"
                + "<Override PartName=\"/xl/workbook.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/>"
                + "<Override PartName=\"/xl/worksheets/sheet1.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>"
                + "<Override PartName=\"/xl/worksheets/sheet2.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>"
                + "<Override PartName=\"/xl/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml\"/>"
                + "</Types>";
    }

    private static String rootRelsXml() {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">"
                + "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"xl/workbook.xml\"/>"
                + "</Relationships>";
    }

    private static String workbookXml() {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                + "<workbook xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\""
                + " xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\">"
                + "<sheets>"
                + "<sheet name=\"Bảng điểm\" sheetId=\"1\" r:id=\"rId1\"/>"
                + "<sheet name=\"Tổng kết\" sheetId=\"2\" r:id=\"rId2\"/>"
                + "</sheets>"
                + "</workbook>";
    }

    private static String workbookRelsXml() {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">"
                + "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet1.xml\"/>"
                + "<Relationship Id=\"rId2\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet2.xml\"/>"
                + "<Relationship Id=\"rId3\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles\" Target=\"styles.xml\"/>"
                + "</Relationships>";
    }

    /**
     * Style table:
     * 0 = mặc định; 1 = tiêu đề bảng (đậm, nền xanh nhạt, viền, căn giữa, xuống dòng);
     * 2 = chữ thường có viền; 3 = số nguyên (0) có viền; 4 = điểm số (0.00) có viền;
     * 5 = nhãn đậm ở sheet Tổng kết; 6 = chữ căn giữa có viền; 7 = chữ xuống dòng (ghi chú).
     */
    private static String stylesXml() {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                + "<styleSheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\">"
                + "<fonts count=\"2\">"
                + "<font><sz val=\"11\"/><name val=\"Calibri\"/></font>"
                + "<font><b/><sz val=\"11\"/><name val=\"Calibri\"/></font>"
                + "</fonts>"
                + "<fills count=\"3\">"
                + "<fill><patternFill patternType=\"none\"/></fill>"
                + "<fill><patternFill patternType=\"gray125\"/></fill>"
                + "<fill><patternFill patternType=\"solid\"><fgColor rgb=\"FFD9E1F2\"/><bgColor indexed=\"64\"/></patternFill></fill>"
                + "</fills>"
                + "<borders count=\"2\">"
                + "<border><left/><right/><top/><bottom/><diagonal/></border>"
                + "<border>"
                + "<left style=\"thin\"><color rgb=\"FFD9D9D9\"/></left>"
                + "<right style=\"thin\"><color rgb=\"FFD9D9D9\"/></right>"
                + "<top style=\"thin\"><color rgb=\"FFD9D9D9\"/></top>"
                + "<bottom style=\"thin\"><color rgb=\"FFD9D9D9\"/></bottom>"
                + "<diagonal/>"
                + "</border>"
                + "</borders>"
                + "<cellStyleXfs count=\"1\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\"/></cellStyleXfs>"
                + "<cellXfs count=\"8\">"
                + "<xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\"/>"
                + "<xf numFmtId=\"0\" fontId=\"1\" fillId=\"2\" borderId=\"1\" xfId=\"0\" applyFont=\"1\" applyFill=\"1\" applyBorder=\"1\" applyAlignment=\"1\">"
                + "<alignment horizontal=\"center\" vertical=\"center\" wrapText=\"1\"/></xf>"
                + "<xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"1\" xfId=\"0\" applyBorder=\"1\"/>"
                + "<xf numFmtId=\"1\" fontId=\"0\" fillId=\"0\" borderId=\"1\" xfId=\"0\" applyNumberFormat=\"1\" applyBorder=\"1\" applyAlignment=\"1\">"
                + "<alignment horizontal=\"right\"/></xf>"
                + "<xf numFmtId=\"2\" fontId=\"0\" fillId=\"0\" borderId=\"1\" xfId=\"0\" applyNumberFormat=\"1\" applyBorder=\"1\" applyAlignment=\"1\">"
                + "<alignment horizontal=\"right\"/></xf>"
                + "<xf numFmtId=\"0\" fontId=\"1\" fillId=\"0\" borderId=\"1\" xfId=\"0\" applyFont=\"1\" applyBorder=\"1\"/>"
                + "<xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"1\" xfId=\"0\" applyBorder=\"1\" applyAlignment=\"1\">"
                + "<alignment horizontal=\"center\"/></xf>"
                + "<xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"1\" xfId=\"0\" applyBorder=\"1\" applyAlignment=\"1\">"
                + "<alignment wrapText=\"1\"/></xf>"
                + "</cellXfs>"
                + "</styleSheet>";
    }
}
