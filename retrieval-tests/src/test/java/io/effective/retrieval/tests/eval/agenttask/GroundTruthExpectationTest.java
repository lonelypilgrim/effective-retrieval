package io.effective.retrieval.tests.eval.agenttask;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.runtime.negative.Severity;
import io.effective.retrieval.core.runtime.trace.TableTraceResult.Access;
import io.effective.retrieval.tests.eval.agenttask.GroundTruthExpectation.CompletenessExpectation;
import io.effective.retrieval.tests.eval.agenttask.GroundTruthExpectation.CoverageGapExpectation;
import io.effective.retrieval.tests.eval.agenttask.GroundTruthExpectation.DoNotRenameExpectation;
import io.effective.retrieval.tests.eval.agenttask.GroundTruthExpectation.TableReadersExpectation;
import io.effective.retrieval.tests.eval.agenttask.GroundTruthExpectation.Tier1PrecisionExpectation;
import io.effective.retrieval.tests.eval.agenttask.GroundTruthExpectation.TokenBudgetExpectation;
import org.junit.jupiter.api.Test;

/**
 * Feature 170 (T004) — derived-or-throw coverage for the sealed {@link GroundTruthExpectation}
 * hierarchy (data-model §GroundTruthExpectation; FR-002/FR-016; Edge Case "Malformed/null
 * expectation"). One happy + one malformed case per variant (≥6 cases). A malformed/null combination
 * throws {@link IllegalArgumentException} at construction so fixture-id drift surfaces loudly, never as
 * a trivial pass.
 */
class GroundTruthExpectationTest {

    // ---- CompletenessExpectation ---------------------------------------------------------------

    @Test
    void completenessHappyConstructs() {
        assertThatCode(() -> new CompletenessExpectation(
                "test.junit.method:...FooServiceTest#shouldLoadFoo", "callers", 3))
                .doesNotThrowAnyException();
    }

    @Test
    void completenessRejectsBlankTierTestIdAndBadDenominator() {
        assertThatThrownBy(() -> new CompletenessExpectation(" ", "callers", 3))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CompletenessExpectation("t", "callers", 0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // ---- TokenBudgetExpectation ----------------------------------------------------------------

    @Test
    void tokenBudgetHappyConstructs() {
        assertThatCode(() -> new TokenBudgetExpectation("java.method:...FooService#loadFoo()", 2000))
                .doesNotThrowAnyException();
    }

    @Test
    void tokenBudgetRejectsBlankSubjectAndNonPositiveBudget() {
        assertThatThrownBy(() -> new TokenBudgetExpectation("", 2000))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TokenBudgetExpectation("subj", 0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // ---- Tier1PrecisionExpectation -------------------------------------------------------------

    @Test
    void tier1PrecisionHappyConstructs() {
        assertThatCode(() -> new Tier1PrecisionExpectation(
                "java.method:...FooService#loadFoo()",
                "test.junit.method:...FooServiceTest#shouldLoadFoo",
                "test.junit.method:...WidgetServiceTest#shouldRenderWidget", 1.0))
                .doesNotThrowAnyException();
    }

    @Test
    void tier1PrecisionRejectsNonDistinctNegativeControlAndBadPak() {
        // negative-control id MUST be distinct from the expected Tier-1 test id.
        assertThatThrownBy(() -> new Tier1PrecisionExpectation("subj", "same", "same", 1.0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Tier1PrecisionExpectation("subj", "t1", "neg", 1.5))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // ---- CoverageGapExpectation ----------------------------------------------------------------

    @Test
    void coverageGapHappyConstructs() {
        assertThatCode(() -> new CoverageGapExpectation(
                "java.method:...FooService#unusedThing()", "java.method:...FooService#loadFoo()"))
                .doesNotThrowAnyException();
    }

    @Test
    void coverageGapRejectsNonDistinctCoveredControl() {
        assertThatThrownBy(() -> new CoverageGapExpectation("same", "same"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CoverageGapExpectation(" ", "covered"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // ---- TableReadersExpectation ---------------------------------------------------------------

    @Test
    void tableReadersHappyConstructs() {
        assertThatCode(() -> new TableReadersExpectation(
                "DOCUMENT",
                "mybatis.statement:com.example.chain.DocumentDao.getDocuments", Access.READ,
                "mybatis.statement:com.example.chain.DocumentDao.markRead", Access.WRITE,
                "NO_SUCH_TABLE"))
                .doesNotThrowAnyException();
    }

    @Test
    void tableReadersRejectsBlankTableAndNonDistinctUnboundControl() {
        assertThatThrownBy(() -> new TableReadersExpectation(
                " ", "r", Access.READ, "w", Access.WRITE, "NO_SUCH"))
                .isInstanceOf(IllegalArgumentException.class);
        // the unbound-table control MUST be distinct from the positive table.
        assertThatThrownBy(() -> new TableReadersExpectation(
                "DOCUMENT", "r", Access.READ, "w", Access.WRITE, "DOCUMENT"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // ---- DoNotRenameExpectation ----------------------------------------------------------------

    @Test
    void doNotRenameHappyConstructs() {
        assertThatCode(() -> new DoNotRenameExpectation(
                "java.method:com.example.chain.DocumentDao#getDocuments()",
                Severity.DO_NOT, Confidence.EXACT, "statementId=getDocuments",
                "java.method:com.example.chain.DocumentDao#touch()"))
                .doesNotThrowAnyException();
    }

    @Test
    void doNotRenameRejectsNonDistinctUnboundControlAndBlankDetail() {
        assertThatThrownBy(() -> new DoNotRenameExpectation(
                "subj", Severity.DO_NOT, Confidence.EXACT, "statementId=x", "subj"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new DoNotRenameExpectation(
                "subj", Severity.DO_NOT, Confidence.EXACT, " ", "ctrl"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
