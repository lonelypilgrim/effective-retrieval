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

class AgentNavigationRetrievalContractTest {
    @Test
    void searchResponseIncludesBoundedPayloadSummaryHandlesAndGeneration() {
        RetrievalService service = serviceWithArtifacts();
        RetrievalControls controls = new RetrievalControls(0.25, 5, 4096, 8, 8, 200, true, Set.of(), Set.of());

        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent("Order", "java.class", "orders", controls);

        assertThat(response.generationId()).isEqualTo("not-indexed");
        assertThat(response.summary()).isEqualTo("2 ranked result(s)");
        assertThat(response.followupHandles()).containsExactly("java.class:OrderRepository", "java.class:OrderService");
        assertThat(response.responseSizeBytes()).isLessThanOrEqualTo(4096);
        assertThat(response.diagnostics()).isEmpty();
    }

    private RetrievalService serviceWithArtifacts() {
        RetrievalService service = new RetrievalService();
        service.addArtifacts(List.of(
                artifact("java.class:OrderService", "OrderService"),
                artifact("java.class:OrderRepository", "OrderRepository"),
                artifact("spring.bean:orderService", "orderService")));
        return service;
    }

    private Artifact artifact(String id, String name) {
        String kind = id.substring(0, id.indexOf(':'));
        Evidence evidence = new Evidence("test", "src/" + name + ".java", 1, 1, name, "fixture", Confidence.EXACT);
        return new Artifact(id, kind, "orders", name, name, "summary", name + " handles Order",
                "src/" + name + ".java", Map.of(), "test", "artifacts-1", List.of(evidence));
    }
}
