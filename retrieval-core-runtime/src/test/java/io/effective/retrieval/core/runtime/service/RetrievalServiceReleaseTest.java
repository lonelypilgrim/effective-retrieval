package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.CachingGraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 383 (FR-004, T005/T006) — {@code release()} is the orchestration layer of the release
 * path, and it is asserted <b>by effect on the collaborators this test owns</b>, never by a flag.
 *
 * <p><b>The vacuous version of this test, and why it is rejected.</b> The obvious assertion is
 * "after release, the artifact list is empty". It would pass against a {@code release()} that
 * clears the list and never touches the search index or the snapshot store — which is precisely
 * NC-001's control 2 leaking through at a layer where {@code LuceneArtifactSearchCloseTest} cannot
 * see it. The test that catches it must observe the two collaborators: the search answers nothing
 * afterwards, and the caching store re-parses instead of serving its retained snapshot.
 *
 * <p><b>A correction this test encodes.</b> Feature 383's spec first listed the in-memory artifact
 * list as one of the resources an evicted project gives back. It is not one, on this path:
 * {@code RetrievalService.addArtifacts} has <b>no production caller</b> (only
 * {@code tests/contract/*}), so a service bound from an on-disk index carries an empty list. The
 * memory a bound project actually holds is the Lucene directory plus cached reader and the parsed
 * graph snapshot. {@code release()} still clears the list — it costs nothing and keeps the method
 * honest if a caller ever appears — but the assertions that matter are the other two.
 */
class RetrievalServiceReleaseTest {

    private static Artifact artifact(String id) {
        return new Artifact(id, "java.class", "module", id.substring(id.lastIndexOf(':') + 1),
                id.substring(id.indexOf(':') + 1), "summary", "OrderService listAll customers",
                "src/main/java/Order.java", Map.of(), "fixture", "gen-1",
                List.of(new Evidence("fixture", "src/main/java/Order.java", 1, 1, "", "fixture",
                        Confidence.EXACT)));
    }

    private static final List<Artifact> CORPUS =
            List.of(artifact("java.class:com.example.OrderService"),
                    artifact("java.class:com.example.RefundService"));

    /** A service whose search and snapshot store both hold real, released-observable state. */
    private record Fixture(RetrievalService service, LuceneArtifactSearch search,
            CachingGraphSnapshotStore store, Path snapshotFile) { }

    private static Fixture wired(Path projectRoot) {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(CORPUS, "gen-1");
        CachingGraphSnapshotStore store = new CachingGraphSnapshotStore();
        Path snapshotFile = IndexingCoordinator.graphSnapshotPath(projectRoot);
        store.save(snapshotFile, new GraphSnapshotStore().build("gen-1", "gen-1", CORPUS, List.of()));
        RetrievalService service = new RetrievalService(null, search, new GraphTraversalService(),
                store, new IndexingManifestStore(), projectRoot);
        service.addArtifacts(CORPUS);
        return new Fixture(service, search, store, snapshotFile);
    }

    @Test
    void release_gives_back_the_search_index_and_the_parsed_snapshot(@TempDir Path projectRoot) {
        Fixture f = wired(projectRoot);
        assertThat(f.search().getById("java.class:com.example.OrderService"))
                .as("precondition: the search is serving").isPresent();
        GraphSnapshot retained = f.store().load(f.snapshotFile());
        assertThat(f.store().load(f.snapshotFile()))
                .as("precondition: the store is caching — same instance on a hit")
                .isSameAs(retained);

        f.service().release();

        assertThat(f.search().getById("java.class:com.example.OrderService"))
                .as("FR-004: release() reached LuceneArtifactSearch.close()")
                .isEmpty();
        assertThat(f.store().load(f.snapshotFile()))
                .as("FR-004: release() reached the snapshot store — it re-parses instead of serving")
                .isNotSameAs(retained);
    }

    @Test
    void release_is_idempotent(@TempDir Path projectRoot) {
        // C14. The cache releases exactly once by construction, but release() must not depend on
        // the caller counting: a partially-failed bind can leave an entry that is released twice.
        Fixture f = wired(projectRoot);
        f.service().release();

        assertThatCode(f.service()::release).doesNotThrowAnyException();
        assertThat(f.search().getById("java.class:com.example.RefundService")).isEmpty();
    }

    @Test
    void a_throwing_search_close_does_not_prevent_the_snapshot_release(@TempDir Path projectRoot) {
        // C16, direction 1. Release order must not become a dependency chain: the eviction that
        // triggered this is already committed, so a failure in one resource must not strand another.
        LuceneArtifactSearch throwing = new LuceneArtifactSearch() {
            @Override
            public synchronized void close() {
                throw new IllegalStateException("close failed");
            }
        };
        throwing.index(CORPUS, "gen-1");
        CachingGraphSnapshotStore store = new CachingGraphSnapshotStore();
        Path snapshotFile = IndexingCoordinator.graphSnapshotPath(projectRoot);
        store.save(snapshotFile, new GraphSnapshotStore().build("gen-1", "gen-1", CORPUS, List.of()));
        RetrievalService service = new RetrievalService(null, throwing, new GraphTraversalService(),
                store, new IndexingManifestStore(), projectRoot);
        GraphSnapshot retained = store.load(snapshotFile);

        assertThatCode(service::release)
                .as("C16: a failing sub-release is swallowed — the eviction is already committed")
                .doesNotThrowAnyException();

        assertThat(store.load(snapshotFile))
                .as("C16: the snapshot is still released even though close() threw")
                .isNotSameAs(retained);
    }

    @Test
    void a_throwing_snapshot_invalidate_does_not_prevent_the_search_release(@TempDir Path projectRoot) {
        // C16, direction 2. Asserting only direction 1 would leave an implementation that happens to
        // call the search first passing while the reverse order is unprotected.
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(CORPUS, "gen-1");
        boolean[] invalidateReached = new boolean[1];
        GraphSnapshotStore throwing = new GraphSnapshotStore() {
            @Override
            public void invalidate() {
                invalidateReached[0] = true;
                throw new IllegalStateException("invalidate failed");
            }
        };
        RetrievalService service = new RetrievalService(null, search, new GraphTraversalService(),
                throwing, new IndexingManifestStore(), projectRoot);

        assertThatCode(service::release).doesNotThrowAnyException();

        // Recording that invalidate() was REACHED is what makes this direction non-vacuous.
        // release() happens to close the search first, so without this the search assertion below
        // is already satisfied before the throw and the test could only fail if close() were
        // dropped entirely — which the first test already covers. Together the two assertions
        // pin the claim under any ordering.
        assertThat(invalidateReached[0])
                .as("the throwing step was actually reached, so the guard is not order-dependent")
                .isTrue();
        assertThat(search.getById("java.class:com.example.OrderService"))
                .as("C16: the search is still released even though invalidate() threw")
                .isEmpty();
    }

    @Test
    void release_on_a_bare_service_with_no_collaborators_is_harmless(@TempDir Path projectRoot) {
        // The facade's unbound placeholder is constructed as `new RetrievalService()` with null
        // collaborators, and the eviction path cannot tell it apart from a wired one.
        RetrievalService bare = new RetrievalService();

        assertThatCode(bare::release).doesNotThrowAnyException();
    }
}
