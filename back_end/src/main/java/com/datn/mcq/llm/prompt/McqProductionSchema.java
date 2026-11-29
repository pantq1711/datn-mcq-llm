package com.datn.mcq.llm.prompt;

/**
 * Schema Gemini cho câu trắc nghiệm (ngày 23/10; đổi thứ tự 29/11 theo phương án 1A): mọi luồng sinh MCQ (job,
 * generate-sync, ma trận) gọi JSON mode kèm schema này, giống sa/tf, để model không viết sai escape LaTeX ngoài cấu trúc
 * JSON. Cùng 7 trường của hợp đồng JSON hiện có; từ 29/11 {@code explanation} đứng ngay sau {@code question_text},
 * trước 4 phương án A-D và {@code correct_option}, để model giải xong bài toán rồi mới viết phương án và chọn đáp án. Từ
 * 25/10 áp dụng cho cả run experiment (cấu hình riêng theo strategy của C1/C2/C3 đã gỡ).
 */
public final class McqProductionSchema {

    public static final String GENERATION_RESPONSE_SCHEMA_JSON = """
            {"type":"OBJECT","properties":{
              "question_text":{"type":"STRING"},
              "explanation":{"type":"STRING"},
              "option_a":{"type":"STRING"},
              "option_b":{"type":"STRING"},
              "option_c":{"type":"STRING"},
              "option_d":{"type":"STRING"},
              "correct_option":{"type":"STRING","enum":["A","B","C","D"]}
            },"required":["question_text","explanation","option_a","option_b","option_c","option_d","correct_option"],
            "propertyOrdering":["question_text","explanation","option_a","option_b","option_c","option_d",
                                "correct_option"]}
            """;

    private McqProductionSchema() {}
}
