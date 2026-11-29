package com.datn.mcq.qc.checker;

import com.datn.mcq.common.util.LatexValidationRules;
import com.datn.mcq.common.util.SimpleJson;
import com.datn.mcq.enums.Option;
import com.datn.mcq.generation.dto.ParsedMcqDto;
import com.datn.mcq.generation.parser.LlmOutputRepair;
import com.datn.mcq.generation.parser.McqJsonParser;
import com.datn.mcq.generation.service.GenerationService;
import com.datn.mcq.qc.dto.QuestionQcInput;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Chặn đầu ra LLM có chữ Latin có dấu nằm trần trong cặp $...$ (dấu $ đặt lệch chỗ làm chữ tiếng Việt bị dính liền),
 * nhưng không chạm vào các lệnh văn bản hợp lệ (\text, \mathrm, \textbf, \textit, \textrm, \mbox, \textnormal), ký hiệu
 * Unicode toán, câu giáo viên sửa, hay bộ kiểm tra dùng cho nhập Word.
 */
class FormatCheckerLatinInMathTest {

    private static final String SHIFTED_DOLLAR_EXPLANATION =
            "Độ dài là $30 \\cdot \\frac{2}{3} = 20$ (m).$Diện tích hình thang là $\\frac{(30+20)\\cdot 18}{2} = 450$ ( m^2).";

    private final FormatChecker formatChecker = new FormatChecker();

    private static QuestionQcInput mcqInput(String questionText, String optionA, String explanation,
                                            boolean validateLatex, boolean llmOutput) {
        return new QuestionQcInput(
                1,
                true,
                questionText,
                optionA,
                "$360\\text{ m}^2$.",
                "$108\\text{ m}^2$.",
                "$112,5\\text{ m}^2$.",
                Option.D,
                explanation,
                validateLatex,
                false,
                null,
                null,
                null,
                false,
                List.of(),
                List.of(),
                List.of(),
                llmOutput
        );
    }

    @Test
    void thongBaoLoiDongVaiTroRetryHintChoLlm() throws IOException {
        String msg = LlmOutputRepair.MSG_BARE_LATIN_IN_MATH;
        assertTrue(msg.contains("$") && msg.contains("\\text{"),
                "Thông báo lỗi phải chỉ rõ cách sửa cho LLM (đặt ngoài $ hoặc trong \\text{...}): " + msg);

        Path relFromBackend = Path.of("..", "front_end", "src", "utils", "exam.utils.ts");
        Path tsFile = Files.exists(relFromBackend)
                ? relFromBackend
                : Path.of("front_end", "src", "utils", "exam.utils.ts");
        String examUtilsTs = Files.readString(tsFile, StandardCharsets.UTF_8);
        Matcher m = Pattern.compile("export const BARE_LATIN_IN_MATH_ISSUE\\s*=\\s*\"((?:\\\\.|[^\"\\\\])*)\";")
                .matcher(examUtilsTs);
        assertTrue(m.find(), "Không tìm thấy hằng BARE_LATIN_IN_MATH_ISSUE trong " + tsFile);
        String tsValue = m.group(1).replace("\\\\", "\\");
        assertEquals(msg, tsValue,
                "Hằng BARE_LATIN_IN_MATH_ISSUE trong exam.utils.ts phải khớp từng ký tự với LlmOutputRepair.MSG_BARE_LATIN_IN_MATH");
    }

    @Test
    void chanDauRaLlmKhiChuTiengVietNamTranTrongDollar() {
        assertTrue(LlmOutputRepair.hasBareAccentedLatinInMath(SHIFTED_DOLLAR_EXPLANATION));

        // 1. Kiểm trực tiếp trên FormatChecker với llmOutput=true, validateLatex=true
        QuestionQcInput directInput = mcqInput(
                "Tính diện tích mảnh vườn hình thang có đáy lớn $30$ m.",
                "$216\\text{ m}^2$.",
                SHIFTED_DOLLAR_EXPLANATION,
                true,
                true
        );
        FormatChecker.FormatCheckOutcome directOutcome = formatChecker.check(directInput);
        assertFalse(directOutcome.passed(), () -> "Phải chặn đầu ra LLM: " + directOutcome.errors());
        assertTrue(directOutcome.errors().contains("explanation: " + LlmOutputRepair.MSG_BARE_LATIN_IN_MATH),
                () -> directOutcome.errors().toString());

        // 2. Đi qua nguyên chuỗi McqJsonParser.parse(..., repair=true) -> GenerationService.mcqQcInput -> FormatChecker
        String rawJson = """
                {
                  "question_text": "Tính diện tích trồng hoa trên mảnh vườn hình thang.",
                  "explanation": "Độ dài là $30 \\\\cdot \\\\frac{2}{3} = 20$ (m).$Diện tích hình thang là $\\\\frac{(30+20)\\\\cdot 18}{2} = 450$ ( m^2).",
                  "option_a": "$216\\\\text{ m}^2$.",
                  "option_b": "$360\\\\text{ m}^2$.",
                  "option_c": "$108\\\\text{ m}^2$.",
                  "option_d": "$112,5\\\\text{ m}^2$.",
                  "correct_option": "D"
                }
                """;
        ParsedMcqDto parsed = McqJsonParser.parse(rawJson, true);
        assertTrue(parsed.parseSuccess(), parsed.parseError());
        FormatChecker.FormatCheckOutcome pipelineOutcome = formatChecker.check(
                GenerationService.mcqQcInput(1, parsed, true, false));
        assertFalse(pipelineOutcome.passed(), () -> "Qua parser repair vẫn phải bị chặn: " + pipelineOutcome.errors());
        assertTrue(pipelineOutcome.errors().contains("explanation: " + LlmOutputRepair.MSG_BARE_LATIN_IN_MATH),
                () -> pipelineOutcome.errors().toString());

        // 3. Cũng chặn khi lỗi nằm ở đề dẫn, phương án hoặc ý Đúng/Sai của đầu ra LLM
        FormatChecker.FormatCheckOutcome stemOutcome = formatChecker.check(mcqInput(
                "Cho $x = 2$ (m).$Diện tích là $3x = 6$.",
                "$216\\text{ m}^2$.",
                "Ta có $3 \\cdot 2 = 6$.",
                true,
                true
        ));
        assertFalse(stemOutcome.passed());
        assertTrue(stemOutcome.errors().contains("question_text: " + LlmOutputRepair.MSG_BARE_LATIN_IN_MATH));

        FormatChecker.FormatCheckOutcome tfOutcome = formatChecker.check(QuestionQcInput.trueFalse(
                2, true,
                "Cho hình chữ nhật có chiều dài $10$ m.",
                List.of("$Diện tích là 20$", "$2 + 3 = 5$", "$4 \\cdot 5 = 20$", "$10 - 2 = 8$"),
                List.of("T", "T", "T", "T"),
                "a) Đúng.",
                true, false, null, List.of()
        ).withLlmOutput(true));
        assertFalse(tfOutcome.passed());
        assertTrue(tfOutcome.errors().contains("statement_a: " + LlmOutputRepair.MSG_BARE_LATIN_IN_MATH));
    }

    @Test
    void khongChanKhiLlmOutputFalseHoacKhongKiemLatexVaKhongAnhHuongLatexValidationRules() {
        // Cùng chuỗi lỗi khi llmOutput=false (bản giáo viên sửa, câu đã lưu): không bị chặn lỗi này
        QuestionQcInput teacherEditInput = mcqInput(
                "Tính diện tích mảnh vườn hình thang có đáy lớn $30$ m.",
                "$216\\text{ m}^2$.",
                SHIFTED_DOLLAR_EXPLANATION,
                true,
                false
        );
        FormatChecker.FormatCheckOutcome teacherOutcome = formatChecker.check(teacherEditInput);
        assertTrue(teacherOutcome.passed(), () -> "llmOutput=false không được bị chặn: " + teacherOutcome.errors());
        assertFalse(teacherOutcome.errors().stream().anyMatch(e -> e.contains(LlmOutputRepair.MSG_BARE_LATIN_IN_MATH)));
        assertFalse(teacherOutcome.warnings().stream().anyMatch(w -> w.contains(LlmOutputRepair.MSG_BARE_LATIN_IN_MATH)));

        // validateLatex=false (môn không phải Toán)
        QuestionQcInput nonMathInput = mcqInput(
                "Câu hỏi môn khác.",
                "Phương án A.",
                SHIFTED_DOLLAR_EXPLANATION,
                false,
                true
        );
        assertTrue(formatChecker.check(nonMathInput).passed());

        // LatexValidationRules (dùng cho ImportPreviewBuilder và QuestionEditService) hoàn toàn không bị ảnh hưởng
        LatexValidationRules.Result rulesResult = LatexValidationRules.check(
                "Độ dài là $30 \\cdot \\frac{2}{3} = 20$ (m).$Diện tích là \\frac{30 \\cdot 18}{2} = 270$ (m).");
        assertFalse(rulesResult.hasErrors(), () -> rulesResult.errors().toString());
    }

    @Test
    void khongBaoNhamLenhVanBanLongNgoacVaUnicodeToan() {
        List<String> validFormulas = List.of(
                "$\\text{cm}^2$",
                "$x = 2 \\text{ (thỏa mãn)}$",
                "$450\\,\\mathrm{đồng}$",
                "$\\textbf{Tổng diện tích} = 450$",
                "$\\textit{chiều rộng} = 21$",
                "$\\textrm{ (nhận)}$",
                "$x > 0 \\mbox{ và thỏa mãn điều kiện}$",
                "$S = 112,5\\textnormal{ mét vuông}$",
                "$\\text { (có khoảng trắng trước ngoặc nhọn)}$",
                "$\\text{đơn vị \\textbf{mét} (ký hiệu {đ} hoặc \\{m\\})}$",
                "$$x = 2 \\text{ (thỏa mãn điều kiện xác định)}$$",
                "Công thức chứa Unicode toán: $\\pi r^2, π \\approx 3,14, ΔABC, α + θ = 90^\\circ, 3 × 4 = 12, m², x ≤ 5$."
        );
        for (String s : validFormulas) {
            assertFalse(LlmOutputRepair.hasBareAccentedLatinInMath(s), "Báo nhầm trên chuỗi hợp lệ: " + s);
            FormatChecker.FormatCheckOutcome outcome = formatChecker.check(mcqInput(
                    "Cho biểu thức hợp lệ " + s,
                    "$216\\text{ m}^2$.",
                    "Lời giải hợp lệ: " + s,
                    true,
                    true
            ));
            assertTrue(outcome.passed(), () -> "FormatChecker báo lỗi nhầm cho '" + s + "': " + outcome.errors());
        }

        // Sau khối \text{...} hợp lệ mà còn chữ tiếng Việt nằm trần trong cùng cặp $...$ thì vẫn phải bắt được
        assertTrue(LlmOutputRepair.hasBareAccentedLatinInMath("$\\text{cm}^2 + diện tích$"));
        // Ngoặc nhọn của \text{ không đóng trước $ thì không được nuốt hết phần chữ trần
        assertTrue(LlmOutputRepair.hasBareAccentedLatinInMath("$\\text{diện tích$"));
        // Lệnh có tiền tố giống nhau nhưng không phải lệnh văn bản (\textwidth) không được bỏ qua chữ trần phía sau
        assertTrue(LlmOutputRepair.hasBareAccentedLatinInMath("$\\textwidth diện tích$"));
    }

    @Test
    void khongBaoNhamTrenCacMauVaFixtureHopLeCuaRepo() throws IOException {
        int checked = 0;
        for (String resource : List.of("/mathtype/thcs50.tex.txt", "/mathtype/chars68.tex.txt", "/mathtype/exprs10.tex.txt")) {
            for (String line : readResource(resource).split("\\R")) {
                String trimmed = line.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                String wrapped = "$" + trimmed + "$";
                assertFalse(LlmOutputRepair.hasBareAccentedLatinInMath(wrapped),
                        () -> "Báo nhầm trong " + resource + ": " + wrapped);
                checked++;
            }
        }
        for (String jsonResource : List.of("/exam-view-batch/golden.json", "/samples/matrix_giuaki1_toan8.json")) {
            List<String> strings = new ArrayList<>();
            collectStrings(SimpleJson.parseObject(readResource(jsonResource)), strings);
            for (String s : strings) {
                assertFalse(LlmOutputRepair.hasBareAccentedLatinInMath(s),
                        () -> "Báo nhầm trong " + jsonResource + ": " + s);
                checked++;
            }
        }
        assertTrue(checked >= 150, "Số chuỗi fixture được kiểm quá ít: " + checked);
    }

    private static String readResource(String path) throws IOException {
        try (InputStream in = FormatCheckerLatinInMathTest.class.getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalStateException("Không tìm thấy tài nguyên test: " + path);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @SuppressWarnings("unchecked")
    private static void collectStrings(Object node, List<String> out) {
        if (node instanceof String s) {
            out.add(s);
        } else if (node instanceof Map<?, ?> map) {
            for (Object v : map.values()) {
                collectStrings(v, out);
            }
        } else if (node instanceof List<?> list) {
            for (Object item : list) {
                collectStrings(item, out);
            }
        }
    }
}
