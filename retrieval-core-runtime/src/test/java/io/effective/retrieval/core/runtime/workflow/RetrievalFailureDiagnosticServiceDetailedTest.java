package io.effective.retrieval.core.runtime.workflow;

import io.effective.retrieval.core.api.workflow.WorkflowDiagnostic;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RetrievalFailureDiagnosticServiceDetailedTest {
    @Test
    void broadQueryDiagnosticSuggestsBoundedAdjustment() {
        WorkflowDiagnostic diagnostic = new RetrievalFailureDiagnosticService().broadQuery();

        assertThat(diagnostic.code()).isEqualTo("retrieval.broad_query");
        assertThat(diagnostic.recoveryHints().getFirst().type().name()).isEqualTo("ADJUST_BOUNDS");
        assertThat(diagnostic.recoveryHints().getFirst().suggestedParameters())
                .containsEntry("max_results", 10)
                .containsEntry("min_score", 0.25);
    }

    @Test
    void overConstrainedDiagnosticDoesNotSuggestRemoteFallback() {
        WorkflowDiagnostic diagnostic = new RetrievalFailureDiagnosticService().overConstrained();

        assertThat(diagnostic.code()).isEqualTo("retrieval.over_constrained");
        assertThat(diagnostic.recoveryHints().getFirst().targetTool()).isEqualTo("search_artifacts");
        assertThat(diagnostic.recoveryHints().getFirst().reason()).doesNotContain("http://", "https://");
    }

    @Test
    void staleGenerationDiagnosticUsesRefreshIndexToolAndLocalOnlyFlag() {
        WorkflowDiagnostic diagnostic = new RetrievalFailureDiagnosticService().staleGeneration("STALE_GRAPH");

        assertThat(diagnostic.code()).isEqualTo("retrieval.stale_generation");
        assertThat(diagnostic.message()).isEqualTo("Retrieval generation is not current: STALE_GRAPH.");
        assertThat(diagnostic.recoveryHints().getFirst().targetTool()).isEqualTo("index_project");
        assertThat(diagnostic.recoveryHints().getFirst().suggestedParameters()).containsEntry("local_only", true);
        assertThat(diagnostic.producer()).isEqualTo("core.workflow");
    }
}
