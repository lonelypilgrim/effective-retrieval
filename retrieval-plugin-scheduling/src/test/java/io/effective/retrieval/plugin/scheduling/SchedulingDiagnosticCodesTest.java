package io.effective.retrieval.plugin.scheduling;

import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T008 (FND, data-model §Diagnostics, contracts/link-and-diagnostics.md) — the v1 diagnostic set is EXACTLY
 * the three honesty codes in order, with the contracted severities and the sample-limit constant.
 */
class SchedulingDiagnosticCodesTest {

    @Test
    void allReturnsExactlyTheThreeOrderedCodes() {
        assertThat(SchedulingDiagnosticCodes.all())
                .containsExactly(
                        "scheduling.target_unresolved",
                        "scheduling.target_ambiguous",
                        "scheduling.cron_placeholder_unresolved");
        assertThat(SchedulingDiagnosticCodes.all()).hasSize(3);
    }

    @Test
    void severitiesAreInfoWarnInfo() {
        assertThat(SchedulingDiagnosticCodes.TARGET_UNRESOLVED_SEVERITY).isEqualTo(DiagnosticSeverity.INFO);
        assertThat(SchedulingDiagnosticCodes.TARGET_AMBIGUOUS_SEVERITY).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(SchedulingDiagnosticCodes.CRON_PLACEHOLDER_UNRESOLVED_SEVERITY)
                .isEqualTo(DiagnosticSeverity.INFO);
    }

    @Test
    void sampleLimitIsTen() {
        assertThat(SchedulingDiagnosticCodes.SAMPLE_LIMIT).isEqualTo(10);
    }
}
