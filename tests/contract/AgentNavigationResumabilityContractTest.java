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

class AgentNavigationResumabilityContractTest {
    @Test
    void truncatesAtItemBoundaryAndReturnsContinuationMetadata() {
        RetrievalService service = new RetrievalService();
        service.addArtifacts(List.of(artifact("java.class:OrderService"), artifact("java.class:OrderRepository")));
        RetrievalControls controls = new RetrievalControls(0.25, 10, 80, 8, 8, 200, true, Set.of(), Set.of());

        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent("Order", null, null, controls);

        assertThat(response.truncated()).isTrue();
        assertThat(response.responseSizeBytes()).isLessThanOrEqualTo(80);
        assertThat(response.continuation().cursor()).isNotBlank();
        assertThat(response.continuation().cursor()).doesNotContain("Order");
        assertThat(response.continuation().followupQuery()).contains("--cursor");
        assertThat(response.diagnostics()).containsExactly("RESPONSE_TRUNCATED_AT_ITEM_BOUNDARY");
    }

    private Artifact artifact(String id) {
        String name = id.substring(id.indexOf(':') + 1);
        Evidence evidence = new Evidence("test", "src/" + name + ".java", 1, 1, name, "fixture", Confidence.EXACT);
        return new Artifact(id, "java.class", "orders", name, name, "summary", name + " Order",
                "src/" + name + ".java", Map.of(), "test", "artifacts-1", List.of(evidence));
    }
}
