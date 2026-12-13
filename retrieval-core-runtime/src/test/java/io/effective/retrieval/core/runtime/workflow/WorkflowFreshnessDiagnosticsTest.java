package io.effective.retrieval.core.runtime.workflow;

import io.effective.retrieval.core.api.workflow.WorkflowDiagnostic;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class WorkflowFreshnessDiagnosticsTest {
    @Test
    void staleGenerationAndMissingLocalPrerequisiteProduceExactRecoveryHints() {
        RetrievalFailureDiagnosticService service = new RetrievalFailureDiagnosticService();

        WorkflowDiagnostic stale = service.staleGeneration("STALE_GRAPH");
        WorkflowDiagnostic missing = service.missingLocalPrerequisite("graph snapshot");

        assertThat(stale.code()).isEqualTo("retrieval.stale_generation");
        assertThat(stale.recoveryHints().getFirst().type().name()).isEqualTo("REFRESH_INDEX");
        assertThat(missing.code()).isEqualTo("retrieval.missing_local_prerequisite");
        assertThat(missing.recoveryHints().getFirst().type().name()).isEqualTo("INSPECT_DOCS");
        assertThat(missing.message()).isEqualTo("Local prerequisite is missing: graph snapshot.");
    }
}
