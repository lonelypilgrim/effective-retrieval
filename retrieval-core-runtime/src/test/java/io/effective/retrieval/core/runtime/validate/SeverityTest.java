package io.effective.retrieval.core.runtime.validate;

import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Feature 151 T006 — {@link Severity#max}/{@link Severity#overall} (FR-009 SAFE-iff-zero-findings rule). */
class SeverityTest {

    @Test
    void maxOrdersBreakingOverReviewOverSafe() {
        assertThat(Severity.max(Severity.SAFE, Severity.REVIEW)).isEqualTo(Severity.REVIEW);
        assertThat(Severity.max(Severity.REVIEW, Severity.BREAKING)).isEqualTo(Severity.BREAKING);
        assertThat(Severity.max(Severity.BREAKING, Severity.SAFE)).isEqualTo(Severity.BREAKING);
        assertThat(Severity.max(Severity.SAFE, Severity.SAFE)).isEqualTo(Severity.SAFE);
    }

    @Test
    void maxToleratesNulls() {
        assertThat(Severity.max(null, Severity.REVIEW)).isEqualTo(Severity.REVIEW);
        assertThat(Severity.max(Severity.BREAKING, null)).isEqualTo(Severity.BREAKING);
        assertThat(Severity.max(null, null)).isEqualTo(Severity.SAFE);
    }

    @Test
    void overallOfEmptyIsSafe() {
        assertThat(Severity.overall(List.of())).isEqualTo(Severity.SAFE);
        assertThat(Severity.overall(null)).isEqualTo(Severity.SAFE);
    }

    @Test
    void overallIsMaxOfFindings() {
        assertThat(Severity.overall(List.of(Severity.REVIEW, Severity.REVIEW))).isEqualTo(Severity.REVIEW);
        assertThat(Severity.overall(List.of(Severity.REVIEW, Severity.BREAKING, Severity.SAFE)))
                .isEqualTo(Severity.BREAKING);
        assertThat(Severity.overall(List.of(Severity.SAFE))).isEqualTo(Severity.SAFE);
    }
}
