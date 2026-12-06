package com.datn.mcq.exam;

import com.datn.mcq.config.TestSafetyConfiguration;
import com.datn.mcq.exam.export.PandocTestSupport;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.w3c.dom.Element;
import org.xml.sax.InputSource;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.StringReader;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Một câu do worker sinh đi từ ô ma trận qua Giữ, DOCX thật và hai bài nộp qua API. */
@SpringBootTest
@Import(TestSafetyConfiguration.class)
class ExamTrueFalseThroughGradingTest extends ExamFlowTestBase {

    private static final String WORD_NS = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
    private static final String TOKEN_HEADER = "X-Attempt-Token";
    private static final List<String> KEYS = List.of("a", "b", "c", "d");
    private static final List<String> LEVELS = List.of("easy", "easy", "medium", "hard");
    private static final List<String> LABELS = List.of("T", "F", "T", "F");
    private static final List<String> TEXTS = List.of("Ý một số 1.", "Ý hai số 1.", "Ý ba số 1.", "Ý bốn số 1.");

    @DynamicPropertySource
    static void pandoc(DynamicPropertyRegistry registry) {
        registry.add("app.export.pandoc-path", () -> PandocTestSupport.find().orElse("pandoc"));
    }

    @Test
    void bonYTuMaTranQuaWordVaChamTheoViTri() throws Exception {
        assumeTrue(PandocTestSupport.find().isPresent(), "máy không có pandoc để xuất DOCX thật");
        int matrix = createMatrix("""
                {"part":"II","questionType":"tf","statementDifficulties":["easy","easy","medium","hard"],
                 "questionCount":1,"topic":"Hằng đẳng thức",
                 "learningOutcomes":{"easy":"Nhận biết.","medium":"Khai triển.","hard":"Vận dụng."}}
                """);
        int exam = build(matrix).required("examId").asInt();
        String examPath = "/api/exams/" + exam;
        int slot = slotId(exam, cellId(matrix, 1), 1);
        assertEquals("generating", slotState(slot));
        generator.tfLabels = LABELS.toArray(String[]::new);
        SOLVER.tfJudges = String.join(",", LABELS);
        settle(exam);
        assertEquals(1, generator.prompts.size());
        assertEquals(1, SOLVER.calls);

        JsonNode ready = onlyTfItem(json(perform(get(examPath)).andExpect(status().isOk())).required("parts"));
        assertEquals("ready", ready.required("state").asText());
        assertEquals("passed", ready.required("qcState").asText());
        assertEquals(slot, ready.required("slotId").asInt());
        int question = ready.required("questionId").asInt();
        assertTrue(question > 0);
        assertStatements(ready.required("statements"), true);
        assertEquals(LEVELS, ready.required("statements").findValuesAsText("difficulty"));

        JsonNode kept = json(perform(post(examPath + "/slots/" + slot + "/keep")).andExpect(status().isOk()));
        assertEquals("kept", kept.required("state").asText());
        int bankItem = kept.required("bankItemId").asInt();
        assertEquals(question, count("SELECT source_question_id FROM bank_item WHERE id = ?", bankItem));
        assertStatements(kept.required("statements"), true);
        assertEquals(LEVELS, kept.required("statements").findValuesAsText("difficulty"));

        byte[] docx = perform(get(examPath + "/export/docx").param("content", "all"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        assertDocx(docx);

        String assignments = examPath + "/assignments";
        JsonNode assignment = json(postJson(assignments, objectMapper.writeValueAsString(Map.of(
                "durationMinutes", 45, "closesAt", Instant.now().plus(2, ChronoUnit.HOURS).toString(),
                "showScore", true, "showSolutions", true, "consentConfirmed", true, "identityMode", "seat",
                "classes", List.of(Map.of("classLabel", "8A1", "size", 2)))))
                .andExpect(status().isCreated()));
        int assignmentId = assignment.required("assignmentId").asInt();
        assertEquals(bankItem, count("SELECT bank_item_id FROM assignment_item WHERE assignment_id = ? AND slot_id = ?",
                assignmentId, slot));
        String code = assignment.required("publicCode").asText();
        List<String> swapped = List.of("T", "T", "F", "F");
        String fullToken = submit(code, 1, slot, LABELS);
        String swappedToken = submit(code, 2, slot, swapped);

        perform(post(assignments + "/" + assignmentId + "/close")).andExpect(status().isOk());
        // Mô phỏng đã qua ân hạn như AssignmentTestBase; không thay câu, bài nộp hay dữ liệu điểm.
        assertEquals(1, jdbc.update("UPDATE exam_assignment SET closed_at = closed_at - interval '3 minutes'"
                + " WHERE id = ?", assignmentId));
        assertResult(fullToken, slot, LABELS, List.of(true, true, true, true), "1.0");
        assertResult(swappedToken, slot, swapped, List.of(true, false, false, true), "0.25");
    }

    private String submit(String code, int seat, int slot, List<String> choices) throws Exception {
        JsonNode start = json(mockMvc.perform(post("/api/public/assignments/" + code + "/attempts")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("classLabel", "8A1", "seatNo", seat))))
                .andExpect(status().isCreated()));
        JsonNode item = onlyTfItem(start.required("parts"));
        assertEquals(slot, item.required("slotId").asInt());
        assertStatements(item.required("statements"), false);
        String token = start.required("attemptToken").asText();
        Map<String, String> tf = Map.of("a", choices.get(0), "b", choices.get(1), "c", choices.get(2), "d", choices.get(3));
        JsonNode response = json(mockMvc.perform(post("/api/public/attempts/current/submit").header(TOKEN_HEADER, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("answers", List.of(Map.of("slotId", slot, "tf", tf))))))
                .andExpect(status().isOk()));
        assertTrue(response.hasNonNull("submittedAt"));
        assertFalse(response.has("result"));
        return token;
    }

    private void assertResult(String token, int slot, List<String> choices, List<Boolean> correct, String score)
            throws Exception {
        JsonNode released = json(mockMvc.perform(get("/api/public/attempts/current").header(TOKEN_HEADER, token))
                .andExpect(status().isOk()));
        assertTrue(released.required("resultsReleased").asBoolean());
        assertEquals(0, new BigDecimal(score).compareTo(released.required("result").required("score").decimalValue()));
        JsonNode item = onlyTfItem(released.required("review"));
        assertEquals(slot, item.required("slotId").asInt());
        assertEquals(0, new BigDecimal(score).compareTo(item.required("score").decimalValue()));
        assertEquals(correct.stream().filter(Boolean::booleanValue).count(), item.required("correctCount").asLong());
        JsonNode statements = item.required("statements");
        assertStatements(statements, true);
        assertEquals(choices, statements.findValuesAsText("yourAnswer"));
        assertEquals(correct, statements.findValues("correct").stream().map(JsonNode::asBoolean).toList());
    }

    private static JsonNode onlyTfItem(JsonNode parts) {
        List<JsonNode> tfParts = IntStream.range(0, parts.size()).mapToObj(parts::get)
                .filter(p -> "II".equals(p.required("part").asText())).toList();
        assertEquals(1, tfParts.size());
        JsonNode items = tfParts.getFirst().required("items");
        assertEquals(1, items.size());
        JsonNode item = items.get(0);
        assertEquals("tf", item.required("questionType").asText());
        return item;
    }

    private static void assertStatements(JsonNode statements, boolean hasLabels) {
        assertEquals(4, statements.size());
        assertEquals(KEYS, statements.findValuesAsText("key"));
        assertEquals(TEXTS, statements.findValuesAsText("text"));
        assertEquals(hasLabels ? LABELS : List.of(), statements.findValuesAsText("label"));
    }

    private static void assertDocx(byte[] docx) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newDefaultNSInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        Element document = factory.newDocumentBuilder()
                .parse(new InputSource(new StringReader(PandocTestSupport.documentXml(docx)))).getDocumentElement();
        List<String> expectedLines = IntStream.range(0, KEYS.size())
                .mapToObj(i -> KEYS.get(i) + ") " + TEXTS.get(i)).toList();
        assertEquals(expectedLines, elements(document, "p").stream().map(ExamTrueFalseThroughGradingTest::wordText)
                .filter(expectedLines::contains).toList(), "DOCX phải đặt đúng nội dung sau từng nhãn a–d");
        List<List<List<String>>> keyTables = elements(document, "tbl").stream()
                .map(table -> elements(table, "tr").stream().map(row -> elements(row, "tc").stream()
                        .map(ExamTrueFalseThroughGradingTest::wordText).toList()).toList())
                .filter(rows -> !rows.isEmpty() && rows.getFirst().equals(List.of("Câu", "Ý", "Đáp án"))).toList();
        assertEquals(List.of(List.of(List.of("Câu", "Ý", "Đáp án"), List.of("1", "a", "Đúng"),
                List.of("", "b", "Sai"), List.of("", "c", "Đúng"), List.of("", "d", "Sai"))), keyTables);
    }

    private static String wordText(Element element) {
        StringBuilder result = new StringBuilder();
        elements(element, "t").forEach(text -> result.append(text.getTextContent()));
        return result.toString().strip();
    }

    private static List<Element> elements(Element parent, String name) {
        var nodes = parent.getElementsByTagNameNS(WORD_NS, name);
        return IntStream.range(0, nodes.getLength()).mapToObj(i -> (Element) nodes.item(i)).toList();
    }
}
