package contract;

import io.effective.retrieval.core.api.workflow.WorkflowDiagnostic;
import io.effective.retrieval.core.runtime.workflow.RetrievalFailureDiagnosticService;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class WorkflowLocalOnlyContractTest {
    @Test
    void recoveryHintsStayLocalWhenPrerequisitesAreMissing() {
        WorkflowDiagnostic diagnostic = new RetrievalFailureDiagnosticService()
                .missingLocalPrerequisite("plugin documentation");

        assertThat(diagnostic.code()).isEqualTo("retrieval.missing_local_prerequisite");
        assertThat(diagnostic.recoveryHints()).singleElement().satisfies(hint -> {
            assertThat(hint.targetTool()).isEqualTo("get_plugin_docs");
            assertThat(hint.suggestedParameters()).containsEntry("local_only", true);
            assertThat(hint.reason()).doesNotContain("http://", "https://");
        });
    }
}
