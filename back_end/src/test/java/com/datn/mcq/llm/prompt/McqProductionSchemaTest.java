package com.datn.mcq.llm.prompt;

import com.datn.mcq.common.util.SimpleJson;
import com.datn.mcq.enums.Option;
import com.datn.mcq.generation.dto.ParsedMcqDto;
import com.datn.mcq.generation.parser.McqJsonParser;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Hợp đồng schema Gemini cho câu trắc nghiệm (29/11, phương án 1A): {@code explanation} đứng ngay sau
 * {@code question_text}, trước 4 phương án A-D và {@code correct_option}, để model tính xong lời giải rồi mới viết
 * phương án; {@link McqJsonParser} đọc theo tên khóa nên giải mã được ở cả hai chế độ.
 */
class McqProductionSchemaTest {

    private static final List<String> EXPECTED_ORDER = List.of(
            "question_text",
            "explanation",
            "option_a",
            "option_b",
            "option_c",
            "option_d",
            "correct_option"
    );

    @Test
    @SuppressWarnings("unchecked")
    void schemaSinhMcqDatExplanationTruocBonPhuongAnVaCorrectOption() {
        Map<String, Object> schema = SimpleJson.parseObject(McqProductionSchema.GENERATION_RESPONSE_SCHEMA_JSON);
        assertEquals("OBJECT", schema.get("type"));
        assertEquals(EXPECTED_ORDER, schema.get("propertyOrdering"));
        assertEquals(EXPECTED_ORDER, schema.get("required"));

        Map<String, Object> props = (Map<String, Object>) schema.get("properties");
        assertEquals(EXPECTED_ORDER, List.copyOf(props.keySet()));
        for (String key : EXPECTED_ORDER) {
            Map<String, Object> prop = (Map<String, Object>) props.get(key);
            assertEquals("STRING", prop.get("type"), "Sai kiểu của trường " + key);
        }
        Map<String, Object> correctOption = (Map<String, Object>) props.get("correct_option");
        assertEquals(List.of("A", "B", "C", "D"), correctOption.get("enum"));
    }

    @Test
    void parserGiaiMaDungJsonTheoThuTuMoiOCaHaiCheDo() {
        String strictJson = """
                {
                  "question_text": "Một mảnh vườn hình thang có đáy lớn $30$ m, đáy nhỏ bằng $\\\\frac{2}{3}$ đáy lớn, chiều cao $18$ m. Trồng hoa trên $\\\\frac{1}{4}$ diện tích mảnh vườn. Diện tích trồng hoa là",
                  "explanation": "Đáy nhỏ là $30 \\\\cdot \\\\frac{2}{3} = 20$ (m).\\\\nDiện tích mảnh vườn là $\\\\frac{(30 + 20) \\\\cdot 18}{2} = 450$ ($\\\\text{m}^2$).\\\\nDiện tích trồng hoa là $450 \\\\cdot \\\\frac{1}{4} = 112,5$ ($\\\\text{m}^2$).",
                  "option_a": "$216\\\\text{ m}^2$.",
                  "option_b": "$360\\\\text{ m}^2$.",
                  "option_c": "$108\\\\text{ m}^2$.",
                  "option_d": "$112,5\\\\text{ m}^2$.",
                  "correct_option": "D"
                }
                """;

        for (boolean repair : List.of(false, true)) {
            ParsedMcqDto parsed = McqJsonParser.parse(strictJson, repair);
            assertTrue(parsed.parseSuccess(), () -> "repair=" + repair + ": " + parsed.parseError());
            assertNull(parsed.parseError());
            assertTrue(parsed.questionText().startsWith("Một mảnh vườn hình thang"));
            assertTrue(parsed.explanation().contains("112,5"));
            assertEquals("$216\\text{ m}^2$.", parsed.optionA());
            assertEquals("$360\\text{ m}^2$.", parsed.optionB());
            assertEquals("$108\\text{ m}^2$.", parsed.optionC());
            assertEquals("$112,5\\text{ m}^2$.", parsed.optionD());
            assertEquals(Option.D, parsed.correctOption());
        }

        // Chế độ repair=true khi JSON mới còn dấu "\" đơn chưa thoát của LaTeX
        String unescapedJson = strictJson.replace("\\\\", "\\");
        ParsedMcqDto repaired = McqJsonParser.parse(unescapedJson, true);
        assertTrue(repaired.parseSuccess(), repaired.parseError());
        assertEquals(Option.D, repaired.correctOption());
        assertEquals("$112,5\\text{ m}^2$.", repaired.optionD());
        assertTrue(repaired.parseWarnings().stream().anyMatch(w -> w.startsWith("json: đã sửa ")));
    }
}
