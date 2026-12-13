package io.effective.retrieval.core.api.model;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TestCoverageDiagnosticCodesTest {
    @Test
    void constantsUseClosedTestCoverageNamespaceAndValidNamespacedValues() {
        assertThat(TestCoverageDiagnosticCodes.NO_ENTRIES).isEqualTo("test_coverage.no_entries");
        assertThat(TestCoverageDiagnosticCodes.SUBJECT_NOT_COVERABLE)
                .isEqualTo("test_coverage.subject_not_coverable");
        // Feature 259 lane (caveat): the recall lower-bound caveat code.
        assertThat(TestCoverageDiagnosticCodes.RECALL_LOWER_BOUND)
                .isEqualTo("test_coverage.recall_lower_bound");
        assertThat(TestCoverageDiagnosticCodes.PRODUCER).isEqualTo("core-runtime");

        // Feature 345 (FR-024): the bound-but-empty generation reason code.
        assertThat(TestCoverageDiagnosticCodes.GENERATION_EMPTY)
                .isEqualTo("test_coverage.generation_empty");

        assertThat(TestCoverageDiagnosticCodes.all())
                .containsExactly(TestCoverageDiagnosticCodes.NO_ENTRIES,
                        TestCoverageDiagnosticCodes.SUBJECT_NOT_COVERABLE,
                        TestCoverageDiagnosticCodes.RECALL_LOWER_BOUND,
                        TestCoverageDiagnosticCodes.GENERATION_EMPTY);

        // The new code is NOT a recall-incompleteness signal: it must not raise feature 259's caveat.
        assertThat(TestCoverageDiagnosticCodes
                .isRecallIncompleteSignal(TestCoverageDiagnosticCodes.GENERATION_EMPTY)).isFalse();

        // Feature 259: the generic recall-incompleteness matcher keys on the suffix only (no framework name).
        assertThat(TestCoverageDiagnosticCodes.isRecallIncompleteSignal("tests.recall_incomplete")).isTrue();
        assertThat(TestCoverageDiagnosticCodes.isRecallIncompleteSignal("test_coverage.no_entries"))
                .isFalse();

        assertThat(TestCoverageDiagnosticCodes.all())
                .allSatisfy(code -> assertThat(NamespacedName.requireValid(code, "code")).isEqualTo(code))
                .allSatisfy(code -> assertThat(code).startsWith("test_coverage."));
    }
}
