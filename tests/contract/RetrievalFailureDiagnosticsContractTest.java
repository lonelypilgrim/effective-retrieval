package contract;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RetrievalFailureDiagnosticsContractTest {
    @Test
    void broadQueryReturnsBroadDiagnosticAndPreservesBoundedResults() {
        RetrievalService service = new RetrievalService();
        service.addArtifacts(List.of(artifact("java.class:Alpha"), artifact("java.class:Beta"), artifact("java.class:Gamma")));

        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent("a", null, null,
                new RetrievalControls(0.25, 2, 4096, 8, 8, 200, true, Set.of(), Set.of()));

        assertThat(response.data()).hasSize(2);
        assertThat(response.diagnostics()).containsExactly("retrieval.broad_query");
    }

    @Test
    void overConstrainedQueryReturnsNoResultsWithDiagnosticOnly() {
        RetrievalService service = new RetrievalService();
        service.addArtifacts(List.of(artifact("java.class:OrderService")));

        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent("OrderService",
                "db.table", "orders", RetrievalControls.defaults());

        assertThat(response.data()).isEmpty();
        assertThat(response.summary()).isEqualTo("0 ranked result(s)");
        assertThat(response.diagnostics()).containsExactly("retrieval.over_constrained");
    }

    private Artifact artifact(String id) {
        String name = id.substring(id.indexOf(':') + 1);
        Evidence evidence = new Evidence("test", "src/" + name + ".java", 1, 1, name, "fixture", Confidence.EXACT);
        return new Artifact(id, "java.class", "orders", name, name, "summary", name + " alpha beta gamma",
                "src/" + name + ".java", Map.of(), "test", "artifacts-1", List.of(evidence));
    }
}
