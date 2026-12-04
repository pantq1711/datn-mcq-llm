package com.datn.mcq.qc.repository;

import com.datn.mcq.enums.CheckType;
import com.datn.mcq.qc.entity.QualityCheckResult;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface QualityCheckResultRepository extends JpaRepository<QualityCheckResult, Integer> {
    List<QualityCheckResult> findByQuestionIdOrderByIdAsc(Integer questionId);
    Optional<QualityCheckResult> findByQuestionIdAndCheckType(Integer questionId, CheckType checkType);

    /**
     * F-07: mọi dòng QC của một tập câu bằng MỘT truy vấn. Mỗi cặp (question_id, check_type) có tối đa một dòng
     * (UNIQUE {@code uq_qcr_question_check}, V1), nên "kết quả mới nhất" chính là dòng duy nhất đó.
     */
    List<QualityCheckResult> findByQuestionIdIn(Collection<Integer> questionIds);

    /**
     * W2-4b (C): đếm số lượt gọi Solver thành công (V21: {@code check_type = 'answer_check'} và có {@code token_count};
     * dòng chép từ bản trước có {@code token_count IS NULL} nên không tính) từ mốc {@code since}. Hotfix 14/11 (Solver hai
     * lượt): dòng có lượt kiểm yêu cầu (kết luận met/partial/not_met, hoặc unchecked vì lượt đó lỗi) tính thêm 1 lượt. Dòng của
     * Solver v5 (một lượt) ghi trước khi đổi phiên bản bị tính dư, chỉ ảnh hưởng ngày đổi phiên bản.
     */
    @Query(value = """
            SELECT count(*) + count(*) FILTER (WHERE request_verdict IN ('met', 'partial', 'not_met')
                OR (request_verdict = 'unchecked' AND request_reason LIKE 'Không kiểm yêu cầu: lượt kiểm yêu cầu lỗi%'))
            FROM quality_check_result
            WHERE check_type = 'answer_check' AND token_count IS NOT NULL AND checked_at >= :since
            """, nativeQuery = true)
    int countSolverCallsSince(@Param("since") LocalDateTime since);

    /** Xóa các dòng QC của một câu theo loại kiểm tra, trong transaction riêng (dùng khi chạy lại QC). */
    @Modifying
    @Transactional
    @Query("DELETE FROM QualityCheckResult q WHERE q.questionId = :questionId AND q.checkType IN :checkTypes")
    int deleteByQuestionIdAndCheckTypes(
            @Param("questionId") Integer questionId,
            @Param("checkTypes") Collection<CheckType> checkTypes);

    /**
     * Ứng viên so trùng (quyết định 2, 8 và 9, 2026-10-21). Truy vấn native CHỈ ĐỌC trên generated_question:
     * <ul>
     *   <li>câu qc_passed hoặc in_bank thuộc một run được so ({@code comparableRunIds});</li>
     *   <li>câu cùng run ({@code runId}) đã có dòng dedup passed, trừ rejected, format_failed, duplicate.</li>
     * </ul>
     * {@code comparableRunIds} do nơi gọi tính theo purpose (experiment: chỉ run đó; production: run production
     * cùng môn), không được rỗng. V4: chỉ lấy câu mcq (chỉ so trùng cùng dạng, quyết định 11 ngày 22/10).
     * Mỗi dòng: id, question_text, option_a, option_b, option_c, option_d, image_key (H7, phương án 2A: chỉ đọc metadata
     * {@code sha256}, không đọc cột BYTEA {@code data}, khớp {@code QuestionImageService.imageKeysBySourceQuestion}).
     */
    @Query(value = """
            SELECT g.id, g.question_text, g.option_a, g.option_b, g.option_c, g.option_d,
                   COALESCE(
                       (SELECT string_agg(CAST(qi.sha256 AS text), ',' ORDER BY qi.role COLLATE "C" ASC, qi.ordinal ASC)
                        FROM question_image qi
                        WHERE qi.generated_question_id = g.id
                          AND qi.role <> 'solution'),
                       ''
                   ) AS image_key
            FROM generated_question g
            LEFT JOIN bank_item bi ON bi.source_question_id = g.id
            WHERE g.id <> :questionId
              AND g.question_type = 'mcq'
              AND (
                    (g.status IN ('qc_passed', 'in_bank') AND g.run_id IN (:comparableRunIds))
                 OR (g.run_id = :runId
                     AND g.status NOT IN ('rejected', 'format_failed', 'duplicate')
                     AND EXISTS (SELECT 1 FROM quality_check_result d
                                 WHERE d.question_id = g.id
                                   AND d.check_type = 'dedup'
                                   AND d.passed = TRUE))
                  )
               AND (
                     (bi.id IS NOT NULL AND bi.visible_to_user_id IS NULL)
                  OR (bi.id IS NOT NULL AND :creatorUserId IS NOT NULL AND bi.visible_to_user_id = :creatorUserId)
                  OR (bi.id IS NULL AND (
                         (:creatorUserId IS NOT NULL AND EXISTS (
                             SELECT 1 FROM exam_slot s
                             JOIN exam e ON s.exam_id = e.id
                             LEFT JOIN generation_job j ON j.exam_slot_id = s.id
                             WHERE (s.generated_question_id = g.id OR j.question_id = g.id)
                               AND e.created_by = :creatorUserId
                         ))
                         OR (:creatorUserId IS NULL)
                     ))
                   )
            ORDER BY g.id
            """, nativeQuery = true)
    List<Object[]> findDedupCandidateRows(
            @Param("questionId") Integer questionId,
            @Param("runId") Integer runId,
            @Param("comparableRunIds") Collection<Integer> comparableRunIds,
            @Param("creatorUserId") Integer creatorUserId);

    /**
     * Ứng viên so trùng của câu Trả lời ngắn (V4): cùng phạm vi và điều kiện như
     * {@link #findDedupCandidateRows}, nhưng chỉ lấy câu sa. Mỗi dòng: id, question_text, sa_answer, image_key.
     */
    @Query(value = """
            SELECT g.id, g.question_text, g.sa_answer,
                   COALESCE(
                       (SELECT string_agg(CAST(qi.sha256 AS text), ',' ORDER BY qi.role COLLATE "C" ASC, qi.ordinal ASC)
                        FROM question_image qi
                        WHERE qi.generated_question_id = g.id
                          AND qi.role <> 'solution'),
                       ''
                   ) AS image_key
            FROM generated_question g
            LEFT JOIN bank_item bi ON bi.source_question_id = g.id
            WHERE g.id <> :questionId
              AND g.question_type = 'sa'
              AND (
                    (g.status IN ('qc_passed', 'in_bank') AND g.run_id IN (:comparableRunIds))
                 OR (g.run_id = :runId
                     AND g.status NOT IN ('rejected', 'format_failed', 'duplicate')
                     AND EXISTS (SELECT 1 FROM quality_check_result d
                                 WHERE d.question_id = g.id
                                   AND d.check_type = 'dedup'
                                   AND d.passed = TRUE))
                  )
               AND (
                     (bi.id IS NOT NULL AND bi.visible_to_user_id IS NULL)
                  OR (bi.id IS NOT NULL AND :creatorUserId IS NOT NULL AND bi.visible_to_user_id = :creatorUserId)
                  OR (bi.id IS NULL AND (
                         (:creatorUserId IS NOT NULL AND EXISTS (
                             SELECT 1 FROM exam_slot s
                             JOIN exam e ON s.exam_id = e.id
                             LEFT JOIN generation_job j ON j.exam_slot_id = s.id
                             WHERE (s.generated_question_id = g.id OR j.question_id = g.id)
                               AND e.created_by = :creatorUserId
                         ))
                         OR (:creatorUserId IS NULL)
                     ))
                   )
            ORDER BY g.id
            """, nativeQuery = true)
    List<Object[]> findShortAnswerDedupCandidateRows(
            @Param("questionId") Integer questionId,
            @Param("runId") Integer runId,
            @Param("comparableRunIds") Collection<Integer> comparableRunIds,
            @Param("creatorUserId") Integer creatorUserId);

    /**
     * Ứng viên so trùng của câu Đúng/Sai (GĐ3): cùng phạm vi và điều kiện như {@link #findDedupCandidateRows}, chỉ
     * lấy câu tf; đọc (chỉ đọc) 4 ý từ generated_question_statement. Mỗi dòng: id, question_text, ý a, b, c, d, image_key.
     */
    @Query(value = """
            SELECT g.id, g.question_text,
                   (SELECT s.statement_text FROM generated_question_statement s
                     WHERE s.question_id = g.id AND s.position = 'a'),
                   (SELECT s.statement_text FROM generated_question_statement s
                     WHERE s.question_id = g.id AND s.position = 'b'),
                   (SELECT s.statement_text FROM generated_question_statement s
                     WHERE s.question_id = g.id AND s.position = 'c'),
                   (SELECT s.statement_text FROM generated_question_statement s
                     WHERE s.question_id = g.id AND s.position = 'd'),
                   COALESCE(
                       (SELECT string_agg(CAST(qi.sha256 AS text), ',' ORDER BY qi.role COLLATE "C" ASC, qi.ordinal ASC)
                        FROM question_image qi
                        WHERE qi.generated_question_id = g.id
                          AND qi.role <> 'solution'),
                       ''
                   ) AS image_key
            FROM generated_question g
            LEFT JOIN bank_item bi ON bi.source_question_id = g.id
            WHERE g.id <> :questionId
              AND g.question_type = 'tf'
              AND (
                    (g.status IN ('qc_passed', 'in_bank') AND g.run_id IN (:comparableRunIds))
                 OR (g.run_id = :runId
                     AND g.status NOT IN ('rejected', 'format_failed', 'duplicate')
                     AND EXISTS (SELECT 1 FROM quality_check_result d
                                 WHERE d.question_id = g.id
                                   AND d.check_type = 'dedup'
                                   AND d.passed = TRUE))
                  )
               AND (
                     (bi.id IS NOT NULL AND bi.visible_to_user_id IS NULL)
                  OR (bi.id IS NOT NULL AND :creatorUserId IS NOT NULL AND bi.visible_to_user_id = :creatorUserId)
                  OR (bi.id IS NULL AND (
                         (:creatorUserId IS NOT NULL AND EXISTS (
                             SELECT 1 FROM exam_slot s
                             JOIN exam e ON s.exam_id = e.id
                             LEFT JOIN generation_job j ON j.exam_slot_id = s.id
                             WHERE (s.generated_question_id = g.id OR j.question_id = g.id)
                               AND e.created_by = :creatorUserId
                         ))
                         OR (:creatorUserId IS NULL)
                     ))
                   )
            ORDER BY g.id
            """, nativeQuery = true)
    List<Object[]> findTrueFalseDedupCandidateRows(
            @Param("questionId") Integer questionId,
            @Param("runId") Integer runId,
            @Param("comparableRunIds") Collection<Integer> comparableRunIds,
            @Param("creatorUserId") Integer creatorUserId);
}
