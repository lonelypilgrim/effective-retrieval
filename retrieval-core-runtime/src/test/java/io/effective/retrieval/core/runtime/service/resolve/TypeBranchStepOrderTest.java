package io.effective.retrieval.core.runtime.service.resolve;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

/** Feature 292 (T018, FR-008) — TYPE branch step order with kind hint. */
class TypeBranchStepOrderTest {

    @TempDir
    Path projectRoot;

    @Test
    void kindPruneBeforeTypeRepresentingRemovalBeforeTwinCollapse() {
        RetrievalService service = ResolveSymbolTestFixtures.service(projectRoot, List.of(
                ResolveSymbolTestFixtures.javaClass("java.class:com.example.T", "T", "com.example.T"),
                misindexedMethod("java.method:com.example.T", "T", "com.example.T")));
        var outcome = service.resolveSymbol(new ResolveSymbolRequest("T", "java.class", null));
        assertThat(outcome.unique().artifactId()).isEqualTo("java.class:com.example.T");
    }

    private static Artifact misindexedMethod(String id, String name, String qn) {
        Evidence evidence = new Evidence("f", "F.java", 1, 1, name, "x", Confidence.EXACT);
        return new Artifact(id, "java.method", "root", name, qn, "s", "t", "F.java:L1",
                Map.of(), "f", "gen-resolve-1", List.of(evidence));
    }
}
