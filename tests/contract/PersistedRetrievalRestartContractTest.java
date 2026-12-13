package contract;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class PersistedRetrievalRestartContractTest {
    @TempDir
    Path tempDir;

    @Test
    void restartedSearchReturnsEquivalentRankAndEvidenceBackedResult() {
        LuceneArtifactSearch beforeRestart = new LuceneArtifactSearch();
        beforeRestart.index(List.of(artifact()));
        beforeRestart.save(tempDir);

        LuceneArtifactSearch afterRestart = new LuceneArtifactSearch();
        afterRestart.load(tempDir);

        RetrievalControls controls = new RetrievalControls(0.25, 5, 32768, 8, 8, 200, true, Set.of(), Set.of());
        assertThat(afterRestart.search("OrderService", null, null, controls))
                .extracting(result -> result.artifactId() + "#" + result.rank() + "#" + result.score())
                .containsExactly("java.class:OrderService#1#1.0");
    }

    private Artifact artifact() {
        Evidence evidence = new Evidence("test", "src/OrderService.java", 4, 8, "class OrderService",
                "fixture", Confidence.EXACT);
        return new Artifact("java.class:OrderService", "java.class", "orders", "OrderService",
                "OrderService", "summary", "OrderService", "src/OrderService.java", Map.of(),
                "test", "artifacts-1", List.of(evidence));
    }
}
