package com.datn.mcq.qc.service;

import com.datn.mcq.catalog.entity.QuestionTemplate;
import com.datn.mcq.catalog.entity.Subject;
import com.datn.mcq.catalog.repository.QuestionTemplateRepository;
import com.datn.mcq.catalog.repository.SubjectRepository;
import com.datn.mcq.config.TestDataCleaner;
import com.datn.mcq.config.TestSafetyConfiguration;
import com.datn.mcq.enums.CheckType;
import com.datn.mcq.enums.Difficulty;
import com.datn.mcq.enums.Option;
import com.datn.mcq.enums.Purpose;
import com.datn.mcq.enums.QuestionStatus;
import com.datn.mcq.enums.QuestionType;
import com.datn.mcq.enums.SourceType;
import com.datn.mcq.enums.Strategy;
import com.datn.mcq.experiment.entity.ExperimentRun;
import com.datn.mcq.experiment.repository.ExperimentRunRepository;
import com.datn.mcq.generation.entity.GeneratedQuestion;
import com.datn.mcq.generation.repository.GeneratedQuestionRepository;
import com.datn.mcq.qc.checker.DedupChecker;
import com.datn.mcq.qc.dto.DedupCandidate;
import com.datn.mcq.qc.dto.DedupOutcome;
import com.datn.mcq.qc.dto.DedupScope;
import com.datn.mcq.qc.dto.DedupStatus;
import com.datn.mcq.qc.entity.QualityCheckResult;
import com.datn.mcq.qc.repository.QualityCheckResultRepository;
import com.datn.mcq.questionimage.RecordingStatementInspector;
import com.datn.mcq.questionimage.service.QuestionImageService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.Query;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * DedupService trên database test: phạm vi ứng viên theo quyết định 2, ghi dòng dedup đúng ràng buộc,
 * thiếu phạm vi hoặc lỗi thì không ghi dòng dedup. Không gọi LLM.
 */
@SpringBootTest
@Import(TestSafetyConfiguration.class)
class DedupServiceIntegrationTest {

    private static final String STEM = "Kết quả của phép tính $\\sqrt{(-5)^2}$ là gì?";
    private static final String SHA_A = "a".repeat(64);
    private static final String SHA_B = "b".repeat(64);
    private static final String SHA_C = "c".repeat(64);
    private static final String SHA_D = "d".repeat(64);
    private static final String SHA_SOL = "e".repeat(64);

    @Autowired
    private DataSource dataSource;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private SubjectRepository subjectRepository;
    @Autowired
    private QuestionTemplateRepository templateRepository;
    @Autowired
    private ExperimentRunRepository runRepository;
    @Autowired
    private GeneratedQuestionRepository questionRepository;
    @Autowired
    private QualityCheckResultRepository qcrRepository;
    @Autowired
    private DedupService dedupService;
    @Autowired
    private QuestionImageService questionImageService;

    private Subject mathSubject;
    private QuestionTemplate mathTemplate;
    private QuestionTemplate otherTemplate;
    private ExperimentRun currentRun;
    private ExperimentRun olderRunSameSubject;
    private ExperimentRun runOtherSubject;
    private Integer imageOwnerId;
    private Integer imageBatchId;

    @BeforeEach
    void setUp() {
        TestDataCleaner.cleanAll(dataSource, jdbcTemplate, "DedupServiceIntegrationTest.setUp");
        mathSubject = subjectRepository.save(new Subject("Toán Dedup"));
        Subject other = subjectRepository.save(new Subject("Toán Khác"));
        mathTemplate = template(mathSubject);
        otherTemplate = template(other);
        currentRun = run(mathSubject);
        olderRunSameSubject = run(mathSubject);
        runOtherSubject = run(other);
        imageOwnerId = null;
        imageBatchId = null;
    }

    private QuestionTemplate template(Subject subject) {
        QuestionTemplate tpl = new QuestionTemplate();
        tpl.setSubjectId(subject.getId());
        tpl.setGradeLevel(8);
        tpl.setTopic("Căn bậc hai");
        tpl.setSourceType(SourceType.TEXT);
        tpl.setSourceQuestion("Câu mẫu?");
        tpl.setIsActive(true);
        return templateRepository.save(tpl);
    }

    private ExperimentRun run(Subject subject) {
        return run(subject, QuestionType.MCQ);
    }

    private ExperimentRun run(Subject subject, QuestionType type) {
        ExperimentRun r = new ExperimentRun();
        r.setSubjectId(subject.getId());
        r.setPurpose(Purpose.PRODUCTION);
        r.setQuestionType(type);
        r.setStrategy(type == QuestionType.MCQ ? Strategy.FEW_SHOT_STRUCTURED : Strategy.ZERO_SHOT);
        r.setModelName("gemini-test");
        r.setTemperature(0.7);
        r.setPromptText("Test prompt");
        r.setStatus("completed");
        r.setStartedAt(LocalDateTime.now());
        return runRepository.save(r);
    }

    private GeneratedQuestion shortAnswerQuestion(ExperimentRun run, QuestionStatus status, String stem, String saAnswer) {
        GeneratedQuestion gq = new GeneratedQuestion();
        gq.setTemplateId(mathTemplate.getId());
        gq.setRunId(run.getId());
        gq.setQuestionType(QuestionType.SA);
        gq.setQuestionText(stem);
        gq.setSaAnswer(saAnswer);
        gq.setExplanation("Lời giải ngắn.");
        gq.setRawLlmOutput("{}");
        gq.setLlmDifficulty(Difficulty.EASY);
        gq.setParseSuccess(true);
        gq.setStatus(status);
        if (status == QuestionStatus.IN_BANK) {
            gq.setFinalDifficulty(Difficulty.EASY);
        }
        gq.setCreatedAt(LocalDateTime.now());
        return questionRepository.save(gq);
    }

    private GeneratedQuestion trueFalseQuestion(ExperimentRun run, QuestionStatus status, String stem, List<String> statements) {
        GeneratedQuestion gq = new GeneratedQuestion();
        gq.setTemplateId(mathTemplate.getId());
        gq.setRunId(run.getId());
        gq.setQuestionType(QuestionType.TF);
        gq.setQuestionText(stem);
        gq.setExplanation("Lời giải đúng sai.");
        gq.setRawLlmOutput("{}");
        gq.setParseSuccess(true);
        gq.setStatus(status);
        gq.setCreatedAt(LocalDateTime.now());
        GeneratedQuestion saved = questionRepository.save(gq);
        String[] positions = {"a", "b", "c", "d"};
        for (int i = 0; i < positions.length; i++) {
            jdbcTemplate.update(
                    "INSERT INTO generated_question_statement (question_id, question_type, position, statement_text, llm_label, llm_difficulty, final_difficulty)"
                            + " VALUES (?, 'tf', ?, ?, 'T', 'easy', ?)",
                    saved.getId(), positions[i], statements.get(i),
                    status == QuestionStatus.IN_BANK ? "easy" : null);
        }
        return saved;
    }

    private void attachImage(Integer questionId, String role, int ordinal, String sha256) {
        if (imageOwnerId == null) {
            imageOwnerId = jdbcTemplate.queryForObject(
                    "INSERT INTO users (email, name, role) VALUES ('dedup-img@test.com', 'GV Hình', 'teacher') RETURNING id",
                    Integer.class);
        }
        if (imageBatchId == null) {
            imageBatchId = jdbcTemplate.queryForObject(
                    "INSERT INTO import_batch (owner_id, display_name, file_sha256, subject_id, grade_level, topic,"
                            + " status, question_count, imported_count, created_at, expires_at, confirmed_at)"
                            + " VALUES (?, 'Lô test dedup', ?, ?, 8, 'Căn bậc hai', 'confirmed', 1, 1,"
                            + " CURRENT_TIMESTAMP, CURRENT_TIMESTAMP + INTERVAL '24 hours', CURRENT_TIMESTAMP)"
                            + " RETURNING id",
                    Integer.class, imageOwnerId, "f".repeat(64), mathSubject.getId());
        }
        jdbcTemplate.update(
                "INSERT INTO question_image (owner_id, import_batch_id, item_key, generated_question_id, role,"
                        + " ordinal, mime, data, byte_size, width_px, height_px, display_width_mm, sha256, source_format)"
                        + " VALUES (?, ?, ?, ?, ?, ?, 'image/png', E'\\\\x89504e47', 4, 10, 10, 50, ?, 'png')",
                imageOwnerId, imageBatchId, "q-" + questionId, questionId, role, ordinal, sha256);
    }

    private GeneratedQuestion question(ExperimentRun run, QuestionStatus status, String stem) {
        GeneratedQuestion gq = new GeneratedQuestion();
        gq.setTemplateId(run.getSubjectId().equals(mathTemplate.getSubjectId())
                ? mathTemplate.getId() : otherTemplate.getId());
        gq.setRunId(run.getId());
        gq.setQuestionText(stem);
        gq.setOptionA("$-5$");
        gq.setOptionB("$5$");
        gq.setOptionC("$-25$");
        gq.setOptionD("$25$");
        gq.setCorrectOption(Option.B);
        gq.setExplanation("Ta có $\\sqrt{A^2} = |A|$.");
        gq.setRawLlmOutput("{}");
        gq.setLlmDifficulty(Difficulty.EASY);
        gq.setParseSuccess(true);
        gq.setStatus(status);
        if (status == QuestionStatus.IN_BANK) {
            gq.setFinalDifficulty(Difficulty.EASY); // chk_gq_in_bank_complete
        }
        gq.setCreatedAt(LocalDateTime.now());
        return questionRepository.save(gq);
    }

    private void markDedupPassed(GeneratedQuestion q) {
        QualityCheckResult row = new QualityCheckResult();
        row.setQuestionId(q.getId());
        row.setCheckType(CheckType.DEDUP);
        row.setPassed(true);
        row.setThresholdUsed(DedupChecker.PROVISIONAL_THRESHOLD);
        row.setCheckedAt(LocalDateTime.now());
        qcrRepository.save(row);
    }

    private DedupCandidate subjectOf(GeneratedQuestion q) {
        return subjectOf(q, "");
    }

    private DedupCandidate subjectOf(GeneratedQuestion q, String imageKey) {
        return new DedupCandidate(q.getId(), q.getQuestionText(), q.getOptionA(), q.getOptionB(),
                q.getOptionC(), q.getOptionD(), imageKey);
    }

    private DedupScope scopeOfCurrentRun() {
        return DedupScope.forProduction(currentRun.getId(), List.of(currentRun.getId(), olderRunSameSubject.getId()));
    }

    private Optional<QualityCheckResult> dedupRow(GeneratedQuestion q) {
        return qcrRepository.findByQuestionIdAndCheckType(q.getId(), CheckType.DEDUP);
    }

    @Test
    void duplicateOfQcPassedQuestionInAnotherRunOfSameSubjectIsRecorded() {
        GeneratedQuestion existing = question(olderRunSameSubject, QuestionStatus.QC_PASSED, STEM);
        GeneratedQuestion fresh = question(currentRun, QuestionStatus.GENERATED, STEM);

        DedupOutcome outcome = dedupService.checkAndRecord(subjectOf(fresh), scopeOfCurrentRun());

        assertEquals(DedupStatus.DUPLICATE, outcome.status());
        QualityCheckResult row = dedupRow(fresh).orElseThrow();
        assertFalse(row.getPassed());
        assertEquals(existing.getId(), row.getComparedToQuestionId());
        assertEquals(1.0, row.getSimilarityScore(), 1e-9);
        assertEquals(DedupChecker.PROVISIONAL_THRESHOLD, row.getThresholdUsed(), 1e-12);
        assertNull(row.getJudgeAnswer());
        assertNull(row.getJudgeModel());
    }

    @Test
    void duplicateOfInBankQuestionIsDetected() {
        GeneratedQuestion inBank = question(olderRunSameSubject, QuestionStatus.IN_BANK, STEM);
        GeneratedQuestion fresh = question(currentRun, QuestionStatus.GENERATED, STEM);

        DedupOutcome outcome = dedupService.checkAndRecord(subjectOf(fresh), scopeOfCurrentRun());

        assertEquals(DedupStatus.DUPLICATE, outcome.status());
        assertEquals(inBank.getId(), outcome.comparedToQuestionId());
    }

    @Test
    void sameContentInAnotherSubjectIsOutOfScope() {
        question(runOtherSubject, QuestionStatus.QC_PASSED, STEM);
        GeneratedQuestion fresh = question(currentRun, QuestionStatus.GENERATED, STEM);

        DedupOutcome outcome = dedupService.checkAndRecord(subjectOf(fresh), scopeOfCurrentRun());

        assertEquals(DedupStatus.NO_DUPLICATE, outcome.status());
        assertTrue(dedupRow(fresh).orElseThrow().getPassed());
    }

    @Test
    void sameRunGeneratedQuestionCountsOnlyWhenItAlreadyHasPassedDedupRow() {
        GeneratedQuestion earlierWithoutDedup = question(currentRun, QuestionStatus.GENERATED, STEM);
        GeneratedQuestion fresh = question(currentRun, QuestionStatus.GENERATED, STEM);
        assertEquals(DedupStatus.NO_DUPLICATE,
                dedupService.checkAndRecord(subjectOf(fresh), scopeOfCurrentRun()).status());

        markDedupPassed(earlierWithoutDedup);
        DedupOutcome outcome = dedupService.checkAndRecord(subjectOf(fresh), scopeOfCurrentRun());
        assertEquals(DedupStatus.DUPLICATE, outcome.status());
        assertEquals(earlierWithoutDedup.getId(), outcome.comparedToQuestionId());
    }

    @Test
    void generatedQuestionOfAnotherRunIsNotACandidateEvenWithPassedDedupRow() {
        GeneratedQuestion otherRunGenerated = question(olderRunSameSubject, QuestionStatus.GENERATED, STEM);
        markDedupPassed(otherRunGenerated);
        GeneratedQuestion fresh = question(currentRun, QuestionStatus.GENERATED, STEM);

        assertEquals(DedupStatus.NO_DUPLICATE,
                dedupService.checkAndRecord(subjectOf(fresh), scopeOfCurrentRun()).status());
    }

    @Test
    void rejectedFormatFailedAndDuplicateQuestionsAreNeverCandidates() {
        for (QuestionStatus excluded : List.of(
                QuestionStatus.REJECTED, QuestionStatus.FORMAT_FAILED, QuestionStatus.DUPLICATE)) {
            GeneratedQuestion q = question(currentRun, excluded, STEM);
            markDedupPassed(q);
        }
        GeneratedQuestion fresh = question(currentRun, QuestionStatus.GENERATED, STEM);

        assertEquals(DedupStatus.NO_DUPLICATE,
                dedupService.checkAndRecord(subjectOf(fresh), scopeOfCurrentRun()).status());
    }

    @Test
    void sameSkillWithDifferentNumbersInBankIsNotDuplicate() {
        question(olderRunSameSubject, QuestionStatus.QC_PASSED, "Kết quả của phép tính $\\sqrt{(-7)^2}$ là gì?");
        GeneratedQuestion fresh = question(currentRun, QuestionStatus.GENERATED, STEM);

        DedupOutcome outcome = dedupService.checkAndRecord(subjectOf(fresh), scopeOfCurrentRun());

        assertEquals(DedupStatus.NO_DUPLICATE, outcome.status());
        QualityCheckResult row = dedupRow(fresh).orElseThrow();
        assertTrue(row.getPassed());
        assertTrue(row.getSimilarityScore() == null || row.getSimilarityScore() < row.getThresholdUsed());
    }

    @Test
    void missingScopeIsErrorAndWritesNoDedupRow() {
        GeneratedQuestion fresh = question(currentRun, QuestionStatus.GENERATED, STEM);

        assertEquals(DedupStatus.ERROR, dedupService.checkAndRecord(subjectOf(fresh), null).status());
        assertEquals(DedupStatus.ERROR,
                dedupService.checkAndRecord(subjectOf(fresh), DedupScope.forProduction(currentRun.getId(), null)).status());
        assertEquals(DedupStatus.ERROR, dedupService.checkAndRecord(subjectOf(fresh),
                DedupScope.forProduction(currentRun.getId(), List.of(olderRunSameSubject.getId()))).status());
        assertEquals(DedupStatus.ERROR, dedupService.checkAndRecord(subjectOf(fresh),
                new DedupScope(Purpose.EXPERIMENT, currentRun.getId(),
                        List.of(currentRun.getId(), olderRunSameSubject.getId()))).status());
        assertTrue(dedupRow(fresh).isEmpty());
    }

    @Test
    void rerunUpdatesTheSingleDedupRow() {
        GeneratedQuestion fresh = question(currentRun, QuestionStatus.GENERATED, STEM);
        dedupService.checkAndRecord(subjectOf(fresh), scopeOfCurrentRun());
        dedupService.checkAndRecord(subjectOf(fresh), scopeOfCurrentRun());

        long rows = qcrRepository.findByQuestionIdOrderByIdAsc(fresh.getId()).stream()
                .filter(r -> r.getCheckType() == CheckType.DEDUP).count();
        assertEquals(1, rows);
    }

    @Test
    void databaseFailureRollsBackAndLeavesNoDedupRow() {
        // Câu không tồn tại: ghi dòng dedup vi phạm khóa ngoại, transaction phải rollback toàn bộ.
        DedupCandidate ghost = new DedupCandidate(Integer.MAX_VALUE, STEM, "$-5$", "$5$", "$-25$", "$25$");

        assertThrows(RuntimeException.class, () -> dedupService.checkAndRecord(ghost, scopeOfCurrentRun()));
        assertTrue(qcrRepository.findByQuestionIdAndCheckType(Integer.MAX_VALUE, CheckType.DEDUP).isEmpty());
    }

    // ---------- imageKey (H7 / phương án 2A) ----------

    @Test
    void bankQuestionWithImageDoesNotMarkTextOnlyLlmQuestionAsDuplicate() {
        GeneratedQuestion inBankWithImage = question(olderRunSameSubject, QuestionStatus.IN_BANK, STEM + "\n⟦img:1⟧");
        attachImage(inBankWithImage.getId(), "stem", 1, SHA_A);
        GeneratedQuestion freshLlm = question(currentRun, QuestionStatus.GENERATED, STEM);

        DedupOutcome outcome = dedupService.checkAndRecord(subjectOf(freshLlm), scopeOfCurrentRun());

        assertEquals(DedupStatus.NO_DUPLICATE, outcome.status(),
                "Câu ngân hàng có ảnh không được báo trùng với câu LLM không ảnh");
        assertTrue(dedupRow(freshLlm).orElseThrow().getPassed());
    }

    @Test
    void bankQuestionWithoutImageAndFreshWithoutImageKeepCurrentDuplicateBehavior() {
        GeneratedQuestion inBankPlain = question(olderRunSameSubject, QuestionStatus.IN_BANK, STEM);
        GeneratedQuestion freshLlm = question(currentRun, QuestionStatus.GENERATED, STEM);

        DedupOutcome outcome = dedupService.checkAndRecord(subjectOf(freshLlm), scopeOfCurrentRun());

        assertEquals(DedupStatus.DUPLICATE, outcome.status());
        assertEquals(inBankPlain.getId(), outcome.comparedToQuestionId());
    }

    @Test
    void sameContentAndSameImageIsDetectedAsDuplicate() {
        GeneratedQuestion inBankWithImage = question(olderRunSameSubject, QuestionStatus.IN_BANK, STEM + "\n⟦img:1⟧");
        attachImage(inBankWithImage.getId(), "stem", 1, SHA_A);
        GeneratedQuestion fresh = question(currentRun, QuestionStatus.GENERATED, STEM + "\n⟦img:1⟧");

        DedupOutcome outcome = dedupService.checkAndRecord(subjectOf(fresh, SHA_A), scopeOfCurrentRun());

        assertEquals(DedupStatus.DUPLICATE, outcome.status());
        assertEquals(inBankWithImage.getId(), outcome.comparedToQuestionId());
    }

    @Test
    void sameContentWithDifferentImageIsNotDuplicate() {
        GeneratedQuestion inBankWithImage = question(olderRunSameSubject, QuestionStatus.IN_BANK, STEM + "\n⟦img:1⟧");
        attachImage(inBankWithImage.getId(), "stem", 1, SHA_A);
        GeneratedQuestion fresh = question(currentRun, QuestionStatus.GENERATED, STEM + "\n⟦img:1⟧");

        DedupOutcome outcome = dedupService.checkAndRecord(subjectOf(fresh, SHA_B), scopeOfCurrentRun());

        assertEquals(DedupStatus.NO_DUPLICATE, outcome.status());
        assertTrue(dedupRow(fresh).orElseThrow().getPassed());
    }

    @Test
    void multipleImagesOrderByRoleCollateCAndOrdinalMatchesCanonicalFunction() {
        GeneratedQuestion inBank = question(olderRunSameSubject, QuestionStatus.IN_BANK, STEM + "\n⟦img:1⟧");
        // Chèn ngược thứ tự role và ordinal để khóa tiêu chí sắp xếp role COLLATE "C" ASC, ordinal ASC.
        attachImage(inBank.getId(), "stem", 3, SHA_C);
        attachImage(inBank.getId(), "option_b", 2, SHA_B);
        attachImage(inBank.getId(), "option_a", 4, SHA_A);
        attachImage(inBank.getId(), "stem", 1, SHA_D);

        String expectedKey = SHA_A + "," + SHA_B + "," + SHA_D + "," + SHA_C;
        assertEquals(expectedKey,
                questionImageService.imageKeysBySourceQuestion(List.of(inBank.getId())).get(inBank.getId()));

        GeneratedQuestion fresh = question(currentRun, QuestionStatus.GENERATED, STEM);
        assertEquals(DedupStatus.DUPLICATE,
                dedupService.checkAndRecord(subjectOf(fresh, expectedKey), scopeOfCurrentRun()).status());
        assertEquals(DedupStatus.NO_DUPLICATE,
                dedupService.checkAndRecord(
                        subjectOf(fresh, SHA_D + "," + SHA_B + "," + SHA_C + "," + SHA_A),
                        scopeOfCurrentRun()).status(),
                "Sai thứ tự role/ordinal không được coi là cùng imageKey");
        assertEquals(DedupStatus.NO_DUPLICATE,
                dedupService.checkAndRecord(subjectOf(fresh, ""), scopeOfCurrentRun()).status());
    }

    @Test
    void solutionImageIsExcludedFromImageKey() {
        GeneratedQuestion onlySolution = question(olderRunSameSubject, QuestionStatus.IN_BANK, STEM);
        attachImage(onlySolution.getId(), "solution", 1, SHA_SOL);
        assertFalse(questionImageService.imageKeysBySourceQuestion(List.of(onlySolution.getId()))
                .containsKey(onlySolution.getId()));

        GeneratedQuestion fresh1 = question(currentRun, QuestionStatus.GENERATED, STEM);
        assertEquals(DedupStatus.DUPLICATE,
                dedupService.checkAndRecord(subjectOf(fresh1, ""), scopeOfCurrentRun()).status(),
                "Chỉ có ảnh solution thì imageKey phải rỗng");
        assertEquals(DedupStatus.NO_DUPLICATE,
                dedupService.checkAndRecord(subjectOf(fresh1, SHA_SOL), scopeOfCurrentRun()).status());

        String otherStem = "Giá trị của biểu thức $\\sqrt{9} + \\sqrt{16}$ là gì?";
        GeneratedQuestion stemAndSolution = question(olderRunSameSubject, QuestionStatus.IN_BANK, otherStem);
        attachImage(stemAndSolution.getId(), "stem", 1, SHA_A);
        attachImage(stemAndSolution.getId(), "solution", 2, SHA_SOL);
        assertEquals(SHA_A, questionImageService.imageKeysBySourceQuestion(List.of(stemAndSolution.getId()))
                .get(stemAndSolution.getId()));

        GeneratedQuestion fresh2 = question(currentRun, QuestionStatus.GENERATED, otherStem);
        assertEquals(DedupStatus.DUPLICATE,
                dedupService.checkAndRecord(subjectOf(fresh2, SHA_A), scopeOfCurrentRun()).status());
        assertEquals(DedupStatus.NO_DUPLICATE,
                dedupService.checkAndRecord(subjectOf(fresh2, SHA_A + "," + SHA_SOL), scopeOfCurrentRun()).status());
        assertEquals(DedupStatus.NO_DUPLICATE,
                dedupService.checkAndRecord(subjectOf(fresh2, ""), scopeOfCurrentRun()).status());
    }

    @Test
    void allThreeNativeQueriesReturnImageKeyMatchingQuestionImageServiceWithoutSelectingByteaData() throws Exception {
        // 1. MCQ: findDedupCandidateRows
        GeneratedQuestion mcqMulti = question(olderRunSameSubject, QuestionStatus.IN_BANK, STEM + "\n⟦img:1⟧");
        attachImage(mcqMulti.getId(), "stem", 2, SHA_C);
        attachImage(mcqMulti.getId(), "option_a", 3, SHA_A);
        attachImage(mcqMulti.getId(), "stem", 1, SHA_B);
        attachImage(mcqMulti.getId(), "solution", 4, SHA_SOL);
        GeneratedQuestion mcqOnlySolution = question(olderRunSameSubject, QuestionStatus.IN_BANK, "Câu MCQ chỉ ảnh lời giải?");
        attachImage(mcqOnlySolution.getId(), "solution", 1, SHA_SOL);
        GeneratedQuestion mcqPlain = question(olderRunSameSubject, QuestionStatus.IN_BANK, "Câu MCQ không ảnh?");
        GeneratedQuestion mcqFresh = question(currentRun, QuestionStatus.GENERATED, "Câu MCQ mới?");

        List<Object[]> mcqRows = qcrRepository.findDedupCandidateRows(
                mcqFresh.getId(), currentRun.getId(),
                List.of(currentRun.getId(), olderRunSameSubject.getId()), null);
        assertNativeImageKeysMatchCanonical(mcqRows, 6,
                List.of(mcqMulti.getId(), mcqOnlySolution.getId(), mcqPlain.getId()));

        // 2. SA: findShortAnswerDedupCandidateRows + DedupService SA
        ExperimentRun saOld = run(mathSubject, QuestionType.SA);
        ExperimentRun saCur = run(mathSubject, QuestionType.SA);
        String saStem = "Tính diện tích hình thang trên hình vẽ biết đáy nhỏ bằng $4$.";
        GeneratedQuestion saWithImg = shortAnswerQuestion(saOld, QuestionStatus.IN_BANK, saStem + "\n⟦img:1⟧", "24");
        attachImage(saWithImg.getId(), "stem", 2, SHA_B);
        attachImage(saWithImg.getId(), "stem", 1, SHA_A);
        attachImage(saWithImg.getId(), "solution", 3, SHA_SOL);
        GeneratedQuestion saPlain = shortAnswerQuestion(saOld, QuestionStatus.IN_BANK, "Tính $12 + 30$.", "42");
        GeneratedQuestion saFresh = shortAnswerQuestion(saCur, QuestionStatus.GENERATED, saStem, "24");

        List<Object[]> saRows = qcrRepository.findShortAnswerDedupCandidateRows(
                saFresh.getId(), saCur.getId(), List.of(saCur.getId(), saOld.getId()), null);
        assertNativeImageKeysMatchCanonical(saRows, 3, List.of(saWithImg.getId(), saPlain.getId()));

        DedupScope saScope = DedupScope.forProduction(saCur.getId(), List.of(saCur.getId(), saOld.getId()));
        assertEquals(DedupStatus.NO_DUPLICATE,
                dedupService.checkAndRecord(DedupCandidate.shortAnswer(saFresh.getId(), saStem, "24", ""), saScope).status(),
                "Câu SA ngân hàng có ảnh không được báo trùng câu SA LLM không ảnh");
        assertEquals(DedupStatus.DUPLICATE,
                dedupService.checkAndRecord(
                        DedupCandidate.shortAnswer(saFresh.getId(), saStem, "24", SHA_A + "," + SHA_B), saScope).status());

        // 3. TF: findTrueFalseDedupCandidateRows + DedupService TF
        ExperimentRun tfOld = run(mathSubject, QuestionType.TF);
        ExperimentRun tfCur = run(mathSubject, QuestionType.TF);
        String tfStem = "Cho hình vẽ sau về tam giác $ABC$. Xét tính đúng sai của các khẳng định:";
        List<String> tfStmts = List.of("Góc $A$ là góc nhọn.", "Cạnh $AB = 3$.", "Cạnh $AC = 4$.", "Chu vi là $12$.");
        GeneratedQuestion tfWithImg = trueFalseQuestion(tfOld, QuestionStatus.IN_BANK, tfStem + "\n⟦img:1⟧", tfStmts);
        attachImage(tfWithImg.getId(), "stem", 2, SHA_C);
        attachImage(tfWithImg.getId(), "statement_d", 1, SHA_B);
        attachImage(tfWithImg.getId(), "statement_a", 3, SHA_A);
        attachImage(tfWithImg.getId(), "solution", 4, SHA_SOL);
        GeneratedQuestion tfPlain = trueFalseQuestion(tfOld, QuestionStatus.IN_BANK,
                "Cho phương trình $x^2 - 1 = 0$.", List.of("Có nghiệm $1$.", "Có nghiệm $-1$.", "Vô nghiệm.", "Nghiệm kép."));
        GeneratedQuestion tfFresh = trueFalseQuestion(tfCur, QuestionStatus.GENERATED, tfStem, tfStmts);

        List<Object[]> tfRows = qcrRepository.findTrueFalseDedupCandidateRows(
                tfFresh.getId(), tfCur.getId(), List.of(tfCur.getId(), tfOld.getId()), null);
        assertNativeImageKeysMatchCanonical(tfRows, 6, List.of(tfWithImg.getId(), tfPlain.getId()));

        DedupScope tfScope = DedupScope.forProduction(tfCur.getId(), List.of(tfCur.getId(), tfOld.getId()));
        assertEquals(DedupStatus.NO_DUPLICATE,
                dedupService.checkAndRecord(DedupCandidate.trueFalse(tfFresh.getId(), tfStem, tfStmts, ""), tfScope).status(),
                "Câu TF ngân hàng có ảnh không được báo trùng câu TF LLM không ảnh");
        assertEquals(DedupStatus.DUPLICATE,
                dedupService.checkAndRecord(
                        DedupCandidate.trueFalse(tfFresh.getId(), tfStem, tfStmts, SHA_A + "," + SHA_B + "," + SHA_C),
                        tfScope).status());

        // 4. Khóa không bao giờ đọc cột BYTEA data trong cả ba native query
        for (String methodName : List.of(
                "findDedupCandidateRows",
                "findShortAnswerDedupCandidateRows",
                "findTrueFalseDedupCandidateRows")) {
            String sql = QualityCheckResultRepository.class
                    .getDeclaredMethod(methodName, Integer.class, Integer.class, Collection.class, Integer.class)
                    .getAnnotation(Query.class)
                    .value();
            assertFalse(RecordingStatementInspector.selectsDataColumn(sql),
                    methodName + " tuyệt đối không được lấy cột BYTEA data");
        }
    }

    @Test
    void overlappingDbCandidateAndExamSlotSiblingsExtraCandidateDoesNotFalseDuplicate() {
        GeneratedQuestion bankWithImage = question(olderRunSameSubject, QuestionStatus.IN_BANK, STEM + "\n⟦img:1⟧");
        attachImage(bankWithImage.getId(), "stem", 1, SHA_A);
        GeneratedQuestion freshLlm = question(currentRun, QuestionStatus.GENERATED, STEM);

        // Mô phỏng ExamSlotSiblings cung cấp cùng câu ngân hàng có hình trong extraCandidates.
        DedupCandidate fromSiblings = new DedupCandidate(
                bankWithImage.getId(), STEM + "\n⟦img:1⟧", "$-5$", "$5$", "$-25$", "$25$", SHA_A);
        DedupScope scopeWithOverlap = scopeOfCurrentRun().withExtraCandidates(List.of(fromSiblings));

        // Câu LLM mới không có ảnh: cả bản từ DB lẫn bản từ extraCandidates đều mang SHA_A nên không báo trùng.
        DedupOutcome textOnlyOutcome = dedupService.checkAndRecord(subjectOf(freshLlm, ""), scopeWithOverlap);
        assertEquals(DedupStatus.NO_DUPLICATE, textOnlyOutcome.status(),
                "Không được để bản DB thiếu imageKey làm kết quả thành DUPLICATE khi extraCandidates đã có imageKey");

        // Cùng ảnh: vẫn báo trùng.
        DedupOutcome sameImageOutcome = dedupService.checkAndRecord(subjectOf(freshLlm, SHA_A), scopeWithOverlap);
        assertEquals(DedupStatus.DUPLICATE, sameImageOutcome.status());
        assertEquals(bankWithImage.getId(), sameImageOutcome.comparedToQuestionId());

        // Khác ảnh: không báo trùng.
        DedupOutcome diffImageOutcome = dedupService.checkAndRecord(subjectOf(freshLlm, SHA_B), scopeWithOverlap);
        assertEquals(DedupStatus.NO_DUPLICATE, diffImageOutcome.status());
    }

    private void assertNativeImageKeysMatchCanonical(List<Object[]> rows, int imageKeyIndex, List<Integer> expectedIds) {
        Map<Integer, String> fromSql = new LinkedHashMap<>();
        for (Object[] row : rows) {
            assertEquals(imageKeyIndex + 1, row.length, "Thiếu cột image_key trong kết quả native query");
            fromSql.put(((Number) row[0]).intValue(), (String) row[imageKeyIndex]);
        }
        Map<Integer, String> canonical = questionImageService.imageKeysBySourceQuestion(expectedIds);
        for (Integer id : expectedIds) {
            assertTrue(fromSql.containsKey(id), "Thiếu ứng viên id=" + id);
            assertEquals(canonical.getOrDefault(id, ""), fromSql.get(id),
                    "imageKey từ native SQL phải khớp tuyệt đối với QuestionImageService cho câu id=" + id);
        }
    }
}
