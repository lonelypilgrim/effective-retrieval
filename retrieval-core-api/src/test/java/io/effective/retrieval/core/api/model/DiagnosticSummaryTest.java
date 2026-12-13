package io.effective.retrieval.core.api.model;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DiagnosticSummaryTest {
    @Test
    void preservesSampledOmittedAndTotalCounts() {
        DiagnosticSummary summary = new DiagnosticSummary("java.call_resolution_fallback", 10, 90, 100);

        assertThat(summary.code()).isEqualTo("java.call_resolution_fallback");
        assertThat(summary.sampledCount()).isEqualTo(10);
        assertThat(summary.omittedCount()).isEqualTo(90);
        assertThat(summary.totalCount()).isEqualTo(100);
    }

    @Test
    void rejectsCountsThatDoNotAddUpToTotal() {
        assertThatThrownBy(() -> new DiagnosticSummary("java.call_resolution_fallback", 10, 90, 99))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("totalCount");
    }

    @Test
    void rejectsNegativeCounts() {
        assertThatThrownBy(() -> new DiagnosticSummary("java.call_resolution_fallback", 0, -1, -1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("counts");
    }

    @Test
    void rejectsBlankOrUppercaseCodes() {
        assertThatThrownBy(() -> new DiagnosticSummary("", 0, 0, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("diagnostic summary code");
        assertThatThrownBy(() -> new DiagnosticSummary("Java.Fallback", 0, 0, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("diagnostic summary code");
    }

    @Test
    void trimsCodeBeforePersistingSummary() {
        DiagnosticSummary summary = new DiagnosticSummary(" java.call_resolution_fallback ", 1, 0, 1);

        assertThat(summary.code()).isEqualTo("java.call_resolution_fallback");
    }
}
