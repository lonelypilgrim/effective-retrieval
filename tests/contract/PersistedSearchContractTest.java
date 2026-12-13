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

class PersistedSearchContractTest {
    @Test
    void appliesRankingThresholdAndMaxResults() {
        RetrievalService service = new RetrievalService();
        service.addArtifacts(List.of(artifact("java.class:OrderService"), artifact("java.class:OrderHelper")));
        RetrievalControls controls = new RetrievalControls(0.8, 1, 32768, 8, 8, 200, true, Set.of(), Set.of());

        assertThat(service.searchArtifacts("Order", null, null, controls))
                .extracting(result -> result.artifactId() + "#" + result.rank() + "#" + result.score())
                .containsExactly("java.class:OrderHelper#1#0.85");
    }

    private Artifact artifact(String id) {
        String name = id.substring(id.indexOf(':') + 1);
        Evidence evidence = new Evidence("test", "src/" + name + ".java", 1, 1, name, "fixture", Confidence.EXACT);
        return new Artifact(id, "java.class", "orders", name, name, "summary", name + " Order",
                "src/" + name + ".java", Map.of(), "test", "artifacts-1", List.of(evidence));
    }
}
