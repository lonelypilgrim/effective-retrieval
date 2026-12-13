package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 174 (T036, SC-006): the pre-open compatibility check adds NEGLIGIBLE happy-path overhead — a
 * compatible load reads only the already-loaded manifest fields for the verdict and adds NO extra Lucene open
 * (the single existing open is unchanged; the incompatible path opens ZERO, asserted in T016).
 */
class HappyPathOverheadTest {
    @TempDir
    Path projectRoot;

    @Test
    void compatibleLoadOpensLuceneExactlyOnceNoExtraOpenForTheVerdict() throws Exception {
        Path root = projectRoot.toAbsolutePath().normalize();
        IncompatibleIndexTestSupport.stageFreshIndex(root);

        AtomicInteger loadCalls = new AtomicInteger();
        LuceneArtifactSearch counting = new LuceneArtifactSearch() {
            @Override
            public synchronized void loadLive(Path workspace) {
                loadCalls.incrementAndGet();
                super.loadLive(workspace);
            }
        };
        RetrievalService service = new RetrievalService(null, counting, new GraphTraversalService(),
                new GraphSnapshotStore(), new IndexingManifestStore(), root);

        RetrievalStatus status = service.loadStoredIndex(root);

        assertThat(status.freshness()).isEqualTo("FRESH");
        assertThat(loadCalls.get())
                .as("the compatible pre-open verdict adds no extra Lucene open beyond the single existing one")
                .isEqualTo(1);
    }
}
