package io.effective.retrieval.core.runtime.workflow;

import io.effective.retrieval.core.api.workflow.WorkflowDiagnostic;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 226 (T004): unit coverage for the {@code filter.path_excluded_all} workflow-diagnostic
 * factory. QUALITATIVE — no count parameter (D-REV4). Mirrors the {@code overConstrained()} shape:
 * WARNING severity, stable workflow producer, a relax-path recovery hint, and a message naming
 * {@code pathFilter}.
 */
class RetrievalFailureDiagnosticServicePathExcludedAllTest {
    @Test
    void pathExcludedAllProducesWarningWithPathFilterMessageAndRelaxHint() {
        WorkflowDiagnostic diagnostic =
                new RetrievalFailureDiagnosticService().pathExcludedAll(List.of("src/main/**"));

        assertThat(diagnostic.code()).isEqualTo("filter.path_excluded_all");
        assertThat(diagnostic.severity()).isEqualTo("WARNING");
        assertThat(diagnostic.message()).contains("pathFilter");
        // Stable workflow producer convention (RC-002) — identical to overConstrained()/staleGeneration().
        assertThat(diagnostic.producer()).isEqualTo("core.workflow");
        assertThat(diagnostic.generationId()).isEqualTo("workflow-generation-local");
        assertThat(diagnostic.recoveryHints()).isNotEmpty();
        assertThat(diagnostic.recoveryHints()).anySatisfy(hint ->
                assertThat(hint.reason().toLowerCase())
                        .containsAnyOf("relax", "widen", "path", "remove"));
    }

    @Test
    void pathExcludedAllEchoesValidGlobsInSortedNaturalOrder() {
        // D-REV4 / FR-010: any glob echoed into the message lists only the supplied valid globs,
        // sorted natural String order so insertion order cannot change the bytes.
        WorkflowDiagnostic unsorted =
                new RetrievalFailureDiagnosticService().pathExcludedAll(List.of("z/**", "a/**"));
        WorkflowDiagnostic sorted =
                new RetrievalFailureDiagnosticService().pathExcludedAll(List.of("a/**", "z/**"));

        assertThat(unsorted.message()).isEqualTo(sorted.message());
    }

    @Test
    void pathExcludedAllIsDeterministicForIdenticalInput() {
        WorkflowDiagnostic first =
                new RetrievalFailureDiagnosticService().pathExcludedAll(List.of("src/main/**"));
        WorkflowDiagnostic second =
                new RetrievalFailureDiagnosticService().pathExcludedAll(List.of("src/main/**"));

        assertThat(first.code()).isEqualTo(second.code());
        assertThat(first.severity()).isEqualTo(second.severity());
        assertThat(first.message()).isEqualTo(second.message());
    }
}
