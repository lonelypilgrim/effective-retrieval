package io.effective.retrieval.core.runtime.workflow;

import io.effective.retrieval.core.api.workflow.WorkflowDiagnostic;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RetrievalFailureDiagnosticServiceTest {
    @Test
    void wrongSurfaceNoResultProducesTrySurfaceHintWithoutFallbackExecution() {
        WorkflowDiagnostic diagnostic = new RetrievalFailureDiagnosticService().wrongSurfaceNoResult(
                "jsp.template", List.of("struts.route-entrypoint", "spring.beans"));

        assertThat(diagnostic.code()).isEqualTo("retrieval.wrong_surface_suspected");
        assertThat(diagnostic.affectedSurface()).isEqualTo("jsp.template");
        assertThat(diagnostic.recoveryHints()).singleElement().satisfies(hint -> {
            assertThat(hint.type().name()).isEqualTo("TRY_SURFACE");
            assertThat(hint.targetSurface()).isEqualTo("struts.route-entrypoint");
            assertThat(hint.suggestedParameters()).containsEntry("artifact_kinds", List.of("struts.route-entrypoint"));
            assertThat(hint.confidence()).isEqualTo(0.92);
        });
    }
}
