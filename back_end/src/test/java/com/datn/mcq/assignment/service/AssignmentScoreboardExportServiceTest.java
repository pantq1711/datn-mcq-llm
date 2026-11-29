package com.datn.mcq.assignment.service;

import com.datn.mcq.assignment.repository.AssignmentRepository;
import com.datn.mcq.assignment.repository.AssignmentRepository.AnswerRow;
import com.datn.mcq.assignment.repository.AssignmentRepository.AssignmentRow;
import com.datn.mcq.assignment.repository.AssignmentRepository.AttemptRow;
import com.datn.mcq.assignment.repository.AssignmentRepository.ClassRow;
import com.datn.mcq.assignment.repository.AssignmentRepository.ItemRow;
import com.datn.mcq.assignment.repository.ItemStatRepository;
import com.datn.mcq.assignment.service.AssignmentService.ScoreboardFile;
import com.datn.mcq.bank.dto.BankItemDto;
import com.datn.mcq.bank.service.BankService;
import com.datn.mcq.common.exception.ApiErrorException;
import com.datn.mcq.config.ExamScoringProperties;
import com.datn.mcq.enums.QuestionType;
import com.datn.mcq.exam.service.ExamAssignmentSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Kiểm thử đơn vị (không DB) cho {@link AssignmentService#exportScoreboard}: bộ lọc lớp/trạng thái, cờ trùng tính trên
 * toàn bộ lượt trước khi lọc, điểm thang 10 khớp {@link AssignmentPaper#score10}, kiểm quyền sở hữu (404) và lỗi 400.
 */
class AssignmentScoreboardExportServiceTest {

    private static final String NS = "http://schemas.openxmlformats.org/spreadsheetml/2006/main";

    private AssignmentRepository repository;
    private AssignmentLoader loader;
    private ExamAssignmentSource examSource;
    private AssignmentService service;

    private AssignmentRow assignment;
    private AssignmentPaper paper;

    @BeforeEach
    void setUp() {
        repository = mock(AssignmentRepository.class);
        loader = mock(AssignmentLoader.class);
        examSource = mock(ExamAssignmentSource.class);
        BankService bankService = mock(BankService.class);
        ItemStatRepository itemStats = mock(ItemStatRepository.class);
        ExamScoringProperties scoringProps = new ExamScoringProperties(
                new BigDecimal("0.25"), new BigDecimal("0.5"),
                List.of(BigDecimal.ZERO, new BigDecimal("0.1"), new BigDecimal("0.25"),
                        new BigDecimal("0.5"), new BigDecimal("1.0")));
        service = new AssignmentService(repository, loader, examSource, bankService, scoringProps, itemStats);

        LocalDateTime now = LocalDateTime.now();
        Scoring scoring = Scoring.of(scoringProps);
        assignment = new AssignmentRow(7, 5, 10, "CODE123456", "Đề giữa kì I", 45, now.plusHours(2),
                true, false, AssignmentRepository.OPEN, null, scoring.toJson(), now.minusHours(1), null,
                AssignmentRepository.MODE_NAME);

        List<ItemRow> items = List.of(
                new ItemRow(101, 1, "mcq", "I", 1, 1),
                new ItemRow(102, 2, "tf", "II", 1, 2),
                new ItemRow(103, 3, "sa", "III", 1, 3)
        );
        Map<Integer, BankItemDto> bank = Map.of(
                1, bankItem(1, QuestionType.MCQ),
                2, bankItem(2, QuestionType.TF),
                3, bankItem(3, QuestionType.SA)
        );
        paper = new AssignmentPaper(items, bank, scoring);

        when(repository.findInExam(7, 5)).thenReturn(Optional.of(assignment));
        when(loader.refresh(eq(assignment), any())).thenReturn(assignment);
        when(loader.paper(assignment)).thenReturn(paper);
        when(repository.classes(7)).thenReturn(List.of(new ClassRow("8A1", 35), new ClassRow("8A2", 36)));
    }

    private static BankItemDto bankItem(int id, QuestionType type) {
        return new BankItemDto(id, id, id, "Q", null, null, null, null, null, null, null, null, type, null, List.of());
    }

    private Map<String, Document> parse(byte[] bytes) throws Exception {
        Map<String, byte[]> entries = new HashMap<>();
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            ZipEntry e;
            while ((e = zis.getNextEntry()) != null) {
                entries.put(e.getName(), zis.readAllBytes());
            }
        }
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setNamespaceAware(true);
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        Map<String, Document> docs = new HashMap<>();
        docs.put("sheet1", f.newDocumentBuilder().parse(new ByteArrayInputStream(entries.get("xl/worksheets/sheet1.xml"))));
        docs.put("sheet2", f.newDocumentBuilder().parse(new ByteArrayInputStream(entries.get("xl/worksheets/sheet2.xml"))));
        return docs;
    }

    private List<List<String>> rows(Document sheet) {
        NodeList rowNodes = sheet.getElementsByTagNameNS(NS, "row");
        List<List<String>> out = new ArrayList<>();
        for (int i = 0; i < rowNodes.getLength(); i++) {
            NodeList cells = ((Element) rowNodes.item(i)).getElementsByTagNameNS(NS, "c");
            List<String> row = new ArrayList<>();
            for (int j = 0; j < cells.getLength(); j++) {
                Element c = (Element) cells.item(j);
                if ("inlineStr".equals(c.getAttribute("t"))) {
                    NodeList ts = c.getElementsByTagNameNS(NS, "t");
                    row.add(ts.getLength() > 0 ? ts.item(0).getTextContent() : null);
                } else {
                    NodeList vs = c.getElementsByTagNameNS(NS, "v");
                    row.add(vs.getLength() > 0 ? vs.item(0).getTextContent() : null);
                }
            }
            out.add(row);
        }
        return out;
    }

    private Map<String, String> summary(Document sheet2) {
        Map<String, String> map = new LinkedHashMap<>();
        List<List<String>> r = rows(sheet2);
        for (int i = 1; i < r.size(); i++) {
            map.put(r.get(i).get(0), r.get(i).get(1));
        }
        return map;
    }

    @Test
    void filtersByClassAndStateWhilePreservingDuplicateFlagAndExactScore10() throws Exception {
        LocalDateTime t0 = LocalDateTime.now().minusMinutes(30);
        // maxScore = 0.25 + 1.0 + 0.5 = 1.75; score = 1.00 → score10 = 1.00 * 10 / 1.75 = 5.71 (HALF_UP)
        AttemptRow anSubmitted = new AttemptRow(1, 7, "8A1", null, "Nguyễn Văn An",
                t0, t0.plusMinutes(45), t0.plusMinutes(20), new BigDecimal("1.00"), new BigDecimal("1.75"));
        AttemptRow anInProgress = new AttemptRow(2, 7, "8A1", null, "nguyễn văn an",
                t0.plusMinutes(2), t0.plusMinutes(47), null, null, null);
        AttemptRow binhSubmitted = new AttemptRow(3, 7, "8A2", null, "Trần Bình",
                t0, t0.plusMinutes(45), t0.plusMinutes(15), new BigDecimal("1.75"), new BigDecimal("1.75"));

        when(repository.attempts(7)).thenReturn(List.of(anSubmitted, anInProgress, binhSubmitted));
        when(repository.answersOfAssignment(7)).thenReturn(List.of(
                new AnswerRow(1, 101, "B", null, null, 1, new BigDecimal("0.25")),
                new AnswerRow(1, 102, null, "TFF-", null, 2, new BigDecimal("0.25")),
                new AnswerRow(1, 103, null, null, "2,5", 1, new BigDecimal("0.50")),
                new AnswerRow(3, 101, "B", null, null, 1, new BigDecimal("0.25")),
                new AnswerRow(3, 102, null, "TFFT", null, 4, new BigDecimal("1.00")),
                new AnswerRow(3, 103, null, null, "2,5", 1, new BigDecimal("0.50"))
        ));

        ScoreboardFile file = service.exportScoreboard(5, 7, 10, List.of("8a1"), List.of("submitted"));
        assertTrue(file.fileName().startsWith("bang-diem-de-giua-ki-i-"), file.fileName());
        assertTrue(file.fileName().endsWith(".xlsx"), file.fileName());

        Map<String, Document> docs = parse(file.content());
        List<List<String>> table = rows(docs.get("sheet1"));
        assertEquals(2, table.size());
        assertEquals("Nguyễn Văn An", table.get(1).get(2));
        assertEquals(AssignmentPaper.score10(new BigDecimal("1.00"), new BigDecimal("1.75")).toPlainString(),
                table.get(1).get(3));
        assertEquals("5.71", table.get(1).get(3));
        assertEquals("4/6", table.get(1).get(5));
        assertEquals("Trùng tên", table.get(1).get(9), "Cờ trùng tính trên toàn bộ lượt trước khi lọc");

        Map<String, String> sum = summary(docs.get("sheet2"));
        assertEquals("8A1", sum.get("Lọc theo lớp"));
        assertEquals("Đã nộp", sum.get("Lọc theo trạng thái"));
        assertEquals("1", sum.get("Tổng số lượt"));
        assertEquals("1", sum.get("Số lượt đã nộp"));
        assertEquals("1", sum.get("Số lượt trùng"));
        assertEquals("5.71", sum.get("Điểm trung bình (thang 10)"));
    }

    @Test
    void rejectsUnknownClassInvalidStateAndForeignOwner() {
        ApiErrorException badClass = assertThrows(ApiErrorException.class,
                () -> service.exportScoreboard(5, 7, 10, List.of("9A9"), null));
        assertEquals("INVALID_REQUEST", badClass.getCode());

        ApiErrorException badState = assertThrows(ApiErrorException.class,
                () -> service.exportScoreboard(5, 7, 10, null, List.of("done")));
        assertEquals("INVALID_REQUEST", badState.getCode());

        doThrow(new NoSuchElementException("Không tìm thấy đề")).when(examSource).requireOwned(5, 99);
        assertThrows(NoSuchElementException.class,
                () -> service.exportScoreboard(5, 7, 99, null, null));
    }

    @Test
    void handlesZeroAttemptsCleanly() throws Exception {
        when(repository.attempts(7)).thenReturn(List.of());
        when(repository.answersOfAssignment(7)).thenReturn(List.of());

        ScoreboardFile file = service.exportScoreboard(5, 7, 10, null, null);
        Map<String, Document> docs = parse(file.content());
        assertEquals(1, rows(docs.get("sheet1")).size());
        Map<String, String> sum = summary(docs.get("sheet2"));
        assertEquals("0", sum.get("Tổng số lượt"));
        assertEquals("0", sum.get("Số lượt đã nộp"));
        assertNull(sum.get("Điểm trung bình (thang 10)"));
    }
}
