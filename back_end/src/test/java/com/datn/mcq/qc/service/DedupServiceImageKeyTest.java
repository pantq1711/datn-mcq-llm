package com.datn.mcq.qc.service;

import com.datn.mcq.qc.dto.DedupCandidate;
import com.datn.mcq.qc.dto.DedupOutcome;
import com.datn.mcq.qc.dto.DedupScope;
import com.datn.mcq.qc.dto.DedupStatus;
import com.datn.mcq.qc.entity.QualityCheckResult;
import com.datn.mcq.qc.repository.QualityCheckResultRepository;
import com.datn.mcq.questionimage.RecordingStatementInspector;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.Query;

import java.lang.reflect.Constructor;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Unit test (không cần DB) xác nhận DedupService đọc đúng cột {@code image_key} cho cả ba dạng câu (MCQ, SA, TF),
 * khớp hợp đồng native SQL của {@link QualityCheckResultRepository} (phương án 2A), không thêm phụ thuộc vào
 * {@code questionimage}, và xử lý đúng trường hợp trùng lặp ứng viên giữa DB với {@code extraCandidates}.
 */
class DedupServiceImageKeyTest {

    private static final String STEM = "Kết quả của phép tính $\\sqrt{(-5)^2}$ là gì?";
    private static final String SHA_A = "a".repeat(64);
    private static final String SHA_B = "b".repeat(64);
    private static final String MULTI_KEY = SHA_A + "," + SHA_B;
    private static final DedupScope SCOPE = DedupScope.forProduction(10, List.of(10, 9));

    private QualityCheckResultRepository repository;
    private DedupService dedupService;

    @BeforeEach
    void setUp() {
        repository = mock(QualityCheckResultRepository.class);
        when(repository.findByQuestionIdAndCheckType(anyInt(), any())).thenReturn(Optional.empty());
        when(repository.saveAndFlush(any(QualityCheckResult.class))).thenAnswer(inv -> inv.getArgument(0));
        dedupService = new DedupService(repository);
    }

    @Test
    void mcqBankCandidateWithImageDoesNotMarkTextOnlySubjectAsDuplicate() {
        when(repository.findDedupCandidateRows(any(), any(), any(), any()))
                .thenReturn(List.<Object[]>of(new Object[]{1, STEM + "\n⟦img:1⟧", "$-5$", "$5$", "$-25$", "$25$", SHA_A}));

        DedupCandidate freshNoImage = new DedupCandidate(2, STEM, "$-5$", "$5$", "$-25$", "$25$", "");
        assertEquals(DedupStatus.NO_DUPLICATE, dedupService.checkAndRecord(freshNoImage, SCOPE).status());

        DedupCandidate freshSameImage = new DedupCandidate(2, STEM, "$-5$", "$5$", "$-25$", "$25$", SHA_A);
        DedupOutcome sameOutcome = dedupService.checkAndRecord(freshSameImage, SCOPE);
        assertEquals(DedupStatus.DUPLICATE, sameOutcome.status());
        assertEquals(1, sameOutcome.comparedToQuestionId());

        DedupCandidate freshDiffImage = new DedupCandidate(2, STEM, "$-5$", "$5$", "$-25$", "$25$", SHA_B);
        assertEquals(DedupStatus.NO_DUPLICATE, dedupService.checkAndRecord(freshDiffImage, SCOPE).status());
    }

    @Test
    void mcqBothWithoutImageStillMatchAsDuplicate() {
        when(repository.findDedupCandidateRows(any(), any(), any(), any()))
                .thenReturn(List.<Object[]>of(new Object[]{1, STEM, "$-5$", "$5$", "$-25$", "$25$", ""}));

        DedupCandidate freshNoImage = new DedupCandidate(2, STEM, "$-5$", "$5$", "$-25$", "$25$", "");
        DedupOutcome outcome = dedupService.checkAndRecord(freshNoImage, SCOPE);
        assertEquals(DedupStatus.DUPLICATE, outcome.status());
        assertEquals(1, outcome.comparedToQuestionId());
    }

    @Test
    void shortAnswerCandidateReadsImageKeyFromRowIndex3() {
        String saStem = "Tính diện tích hình vẽ biết cạnh đáy bằng $4$.";
        when(repository.findShortAnswerDedupCandidateRows(any(), any(), any(), any()))
                .thenReturn(List.<Object[]>of(new Object[]{11, saStem + "\n⟦img:1⟧", "24", MULTI_KEY}));

        assertEquals(DedupStatus.NO_DUPLICATE,
                dedupService.checkAndRecord(DedupCandidate.shortAnswer(12, saStem, "24", ""), SCOPE).status());
        assertEquals(DedupStatus.NO_DUPLICATE,
                dedupService.checkAndRecord(DedupCandidate.shortAnswer(12, saStem, "24", SHA_B + "," + SHA_A), SCOPE).status());
        DedupOutcome same = dedupService.checkAndRecord(
                DedupCandidate.shortAnswer(12, saStem, "24", MULTI_KEY), SCOPE);
        assertEquals(DedupStatus.DUPLICATE, same.status());
        assertEquals(11, same.comparedToQuestionId());
    }

    @Test
    void trueFalseCandidateReadsImageKeyFromRowIndex6() {
        String tfStem = "Cho hình vẽ tam giác $ABC$. Xét các khẳng định sau:";
        List<String> stmts = List.of("Ý một $x = 1$.", "Ý hai $y = 2$.", "Ý ba $z = 3$.", "Ý bốn $t = 4$.");
        when(repository.findTrueFalseDedupCandidateRows(any(), any(), any(), any()))
                .thenReturn(List.<Object[]>of(new Object[]{
                        21, tfStem + "\n⟦img:1⟧", stmts.get(0), stmts.get(1), stmts.get(2), stmts.get(3), MULTI_KEY}));

        assertEquals(DedupStatus.NO_DUPLICATE,
                dedupService.checkAndRecord(DedupCandidate.trueFalse(22, tfStem, stmts, ""), SCOPE).status());
        assertEquals(DedupStatus.NO_DUPLICATE,
                dedupService.checkAndRecord(DedupCandidate.trueFalse(22, tfStem, stmts, SHA_A), SCOPE).status());
        DedupOutcome same = dedupService.checkAndRecord(
                DedupCandidate.trueFalse(22, tfStem, stmts, MULTI_KEY), SCOPE);
        assertEquals(DedupStatus.DUPLICATE, same.status());
        assertEquals(21, same.comparedToQuestionId());
    }

    @Test
    void overlappingDbCandidateAndExtraCandidateBothPreserveImageKey() {
        when(repository.findDedupCandidateRows(any(), any(), any(), any()))
                .thenReturn(List.<Object[]>of(new Object[]{31, STEM + "\n⟦img:1⟧", "$-5$", "$5$", "$-25$", "$25$", SHA_A}));

        DedupCandidate fromSiblings = new DedupCandidate(31, STEM + "\n⟦img:1⟧", "$-5$", "$5$", "$-25$", "$25$", SHA_A);
        DedupScope scopeWithExtra = SCOPE.withExtraCandidates(List.of(fromSiblings));

        DedupCandidate freshNoImage = new DedupCandidate(32, STEM, "$-5$", "$5$", "$-25$", "$25$", "");
        assertEquals(DedupStatus.NO_DUPLICATE, dedupService.checkAndRecord(freshNoImage, scopeWithExtra).status());

        DedupCandidate freshSameImage = new DedupCandidate(32, STEM, "$-5$", "$5$", "$-25$", "$25$", SHA_A);
        DedupOutcome same = dedupService.checkAndRecord(freshSameImage, scopeWithExtra);
        assertEquals(DedupStatus.DUPLICATE, same.status());
        assertEquals(31, same.comparedToQuestionId());
    }

    @Test
    void allThreeNativeQueriesComputeCanonicalImageKeyWithoutSelectingByteaData() throws Exception {
        for (String methodName : List.of(
                "findDedupCandidateRows",
                "findShortAnswerDedupCandidateRows",
                "findTrueFalseDedupCandidateRows")) {
            Query query = QualityCheckResultRepository.class
                    .getDeclaredMethod(methodName, Integer.class, Integer.class, Collection.class, Integer.class)
                    .getAnnotation(Query.class);
            String sql = query.value();
            assertTrue(sql.contains("question_image"), methodName + " phải truy vấn question_image");
            assertTrue(sql.contains("string_agg"), methodName + " phải dùng string_agg");
            assertTrue(sql.contains("COALESCE"), methodName + " phải dùng COALESCE về chuỗi rỗng");
            assertTrue(sql.contains("role <> 'solution'"), methodName + " phải loại role = 'solution'");
            assertTrue(sql.contains("role COLLATE \"C\" ASC, qi.ordinal ASC"),
                    methodName + " phải sắp theo role COLLATE \"C\" ASC, ordinal ASC");
            assertFalse(RecordingStatementInspector.selectsDataColumn(sql),
                    methodName + " tuyệt đối không được lấy cột BYTEA data");
        }
    }

    @Test
    void dedupServiceConstructorUnchangedAndHasNoQuestionImageDependency() {
        Constructor<?>[] ctors = DedupService.class.getDeclaredConstructors();
        assertEquals(1, ctors.length);
        assertEquals(1, ctors[0].getParameterCount());
        assertEquals(QualityCheckResultRepository.class, ctors[0].getParameterTypes()[0]);
    }
}
