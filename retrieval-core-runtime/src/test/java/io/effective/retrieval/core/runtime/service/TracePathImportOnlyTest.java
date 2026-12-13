package io.effective.retrieval.core.runtime.service;

import static io.effective.retrieval.core.runtime.service.ImportOnlyWalkFixture.T;
import static io.effective.retrieval.core.runtime.service.ImportOnlyWalkFixture.U;
import static io.effective.retrieval.core.runtime.service.ImportOnlyWalkFixture.V;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Feature 490 (T032, W3): the shortest-path search is unrestricted, so an unused import is no step of a path. */
class TracePathImportOnlyTest {

    @TempDir
    Path projectRoot;

    @Test
    void anImportOnlyLinkIsNoPathAndAWalkableReferenceIs() {
        RetrievalService service = ImportOnlyWalkFixture.service(projectRoot);

        assertThat(service.tracePath(V, T).paths()).isEmpty();
        assertThat(service.tracePath(U, T).paths()).containsExactly(List.of(U, T));
    }

    @Test
    void theGraphLevelSearchSkipsItToo() {
        GraphTraversalService traversal = new GraphTraversalService();

        assertThat(traversal.findPathWithin(ImportOnlyWalkFixture.snapshot(), V, T, 3, 100).path()).isEmpty();
        assertThat(traversal.findPathWithin(ImportOnlyWalkFixture.snapshot(), U, T, 3, 100).path()).isPresent();
    }
}
