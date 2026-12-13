package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 532: the server rebuilds the child's {@code ATTEMPT_FAILED} diagnostics as the same failure the in-process
 * runner throws, and the shared job-failed factory is the one {@code runJob} uses.
 */
class IndexAttemptFailureOfTest {
    private static final Diagnostic FIRST = diagnostic("index.first", DiagnosticSeverity.ERROR, "first failure");
    private static final Diagnostic SECOND = diagnostic("index.second", DiagnosticSeverity.WARN, "context");

    @Test
    void theChildsDiagnosticsKeepTheirOrderAndTheFirstIsThePrimary() {
        IndexAttemptFailure failure = IndexAttemptFailure.of(List.of(FIRST, SECOND));

        assertThat(failure.diagnostics()).containsExactly(FIRST, SECOND);
        assertThat(failure.diagnostic()).isEqualTo(FIRST);
        assertThat(failure.getMessage()).isEqualTo("first failure");
        assertThat(failure.getCause()).isNull();
    }

    @Test
    void anEmptyOrMissingListIsRefused() {
        assertThatThrownBy(() -> IndexAttemptFailure.of(List.of()))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("diagnostics must not be empty");
        assertThatThrownBy(() -> IndexAttemptFailure.of(null))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("diagnostics must not be empty");
    }

    @Test
    void theJobFailedDiagnosticNamesTheExceptionTypeOnly() {
        Diagnostic diagnostic = AsyncIndexingCoordinator.jobFailedDiagnostic(
                new IllegalStateException("a message that may carry a corpus path"));

        assertThat(diagnostic.code()).isEqualTo("index.job_failed");
        assertThat(diagnostic.severity()).isEqualTo(DiagnosticSeverity.ERROR);
        assertThat(diagnostic.message()).isEqualTo("Background indexing failed: IllegalStateException");
        assertThat(diagnostic.generationId()).isEqualTo("not-indexed");
        assertThat(diagnostic.producer()).isEqualTo("async-indexing-coordinator");
        assertThat(diagnostic.recommendedAction())
                .isEqualTo("Poll index_status or retry index_project after the active writer finishes.");
        assertThat(diagnostic.affectedArtifactIds()).isEmpty();
    }

    private static Diagnostic diagnostic(String code, DiagnosticSeverity severity, String message) {
        return new Diagnostic(code, severity, message, List.of(), null, List.of(), "act", "generation-1", "test");
    }
}
