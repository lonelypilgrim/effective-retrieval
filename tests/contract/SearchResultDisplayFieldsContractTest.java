package contract;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SearchResultDisplayFieldsContractTest {
    @Test
    void agentSearchPreservesDisplayEvidenceAndTruncationMetadata() {
        RetrievalService service = new RetrievalService();
        service.addArtifacts(List.of(
                artifact("java.class:com.example.OrderService", "OrderService",
                        "com.example.OrderService", "src/main/java/com/example/OrderService.java:L12-L42"),
                artifact("spring.bean:orderService", "orderService", null, null)));

        var response = service.searchArtifactsForAgent("service", null, null,
                new RetrievalControls(0.0, 10, 4096, 8, 8, 200, true, Set.of(), Set.of()));

        assertThat(response.truncated()).isFalse();
        assertThat(response.data()).extracting("name").contains("OrderService");
        assertThat(response.data()).extracting("qualifiedName").contains("com.example.OrderService");
        assertThat(response.data()).extracting("sourceLocation")
                .contains("src/main/java/com/example/OrderService.java:L12-L42");
        assertThat(response.data()).anySatisfy(result -> {
            assertThat(result.artifactId()).isEqualTo("spring.bean:orderService");
            assertThat(result.qualifiedName()).isEqualTo("");
            assertThat(result.evidenceAvailable()).isFalse();
        });

        var truncated = service.searchArtifactsForAgent("service", null, null,
                new RetrievalControls(0.0, 10, 180, 8, 8, 200, true, Set.of(), Set.of()));

        assertThat(truncated.truncated()).isTrue();
        assertThat(truncated.continuation().diagnostics()).containsExactly("RESPONSE_TRUNCATED_AT_ITEM_BOUNDARY");
    }

    private Artifact artifact(String id, String name, String qualifiedName, String sourceLocation) {
        Evidence evidence = new Evidence("contract-test", sourceLocation == null ? "missing" : sourceLocation,
                1, 1, name, "fixture", Confidence.EXACT);
        return new Artifact(id, id.substring(0, id.indexOf(':')), "orders", name, qualifiedName,
                "summary", "service " + name, sourceLocation, Map.of(), "contract-test",
                "artifacts-1", List.of(evidence));
    }
}
