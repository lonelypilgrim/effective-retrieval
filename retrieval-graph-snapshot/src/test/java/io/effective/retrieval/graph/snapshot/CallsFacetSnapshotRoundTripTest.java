package io.effective.retrieval.graph.snapshot;

import static io.effective.retrieval.graph.snapshot.CallsFacetFixtures.directMay;
import static io.effective.retrieval.graph.snapshot.CallsFacetFixtures.directMust;
import static io.effective.retrieval.graph.snapshot.CallsFacetFixtures.methodRefMust;
import static io.effective.retrieval.graph.snapshot.CallsFacetFixtures.snapshot;
import static io.effective.retrieval.graph.snapshot.CallsFacetFixtures.unlabelled;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.GraphSnapshotSchemaVersions;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.Link;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 343, FR-010.2 + SC-010 on disk — the two facet keys survive a snapshot round trip, and a snapshot
 * written BEFORE this feature still loads.
 *
 * <p>The PG-5 finding this pins: {@code GraphSnapshotStore} serializes and deserializes link {@code fields}
 * as a free {@code Map<String, Object>}, not a closed DTO. That is what makes "no snapshot schema bump" a
 * measured claim rather than a hope — and the reason NOT to bump matters: bumping
 * {@code GRAPH_SNAPSHOT_V1} would fail-CLOSE every existing snapshot, which directly contradicts SC-010's
 * fail-open. Both halves are asserted here.
 */
class CallsFacetSnapshotRoundTripTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("a snapshot saved WITH the facet keys round-trips them onto the materialized Link")
    void facetKeysRoundTripThroughTheStore() throws Exception {
        GraphSnapshot original = snapshot(List.of(
                directMust("m:A", "m:Subject"),
                methodRefMust("m:B", "m:Subject"),
                directMay("m:C", "m:Subject")));

        Path file = tempDir.resolve("with-keys.json");
        new GraphSnapshotStore().save(file, original);
        GraphSnapshot loaded = new GraphSnapshotStore().load(file);

        assertThat(fieldsOf(loaded, "m:A")).containsEntry("invocationForm", "direct")
                .containsEntry("targetResolution", "must");
        assertThat(fieldsOf(loaded, "m:B")).containsEntry("invocationForm", "method-ref")
                .containsEntry("targetResolution", "must");
        assertThat(fieldsOf(loaded, "m:C")).containsEntry("invocationForm", "direct")
                .containsEntry("targetResolution", "may");
    }

    @Test
    @DisplayName("the filter works on a snapshot read back from DISK, not just on an in-memory build")
    void filterAppliesToALoadedSnapshot() throws Exception {
        // The keys reaching Link.fields on a freshly-built snapshot proves nothing about the walk that
        // actually runs in production, which reads a snapshot materialized from a file.
        GraphSnapshot original = snapshot(List.of(
                directMust("m:Kept", "m:Subject"),
                methodRefMust("m:Ref", "m:Subject"),
                directMay("m:May", "m:Subject")));
        Path file = tempDir.resolve("filterable.json");
        new GraphSnapshotStore().save(file, original);
        GraphSnapshot loaded = new GraphSnapshotStore().load(file);

        GraphTraversalService traversal = new GraphTraversalService();
        assertThat(ids(traversal.findImpacted(loaded, "m:Subject", 1, null, CallsFacetPolicy.defaults())))
                .containsExactly("m:Kept");
        assertThat(ids(traversal.findImpacted(loaded, "m:Subject", 1, null,
                new CallsFacetPolicy(true, true))))
                .containsExactlyInAnyOrder("m:Kept", "m:Ref", "m:May");
    }

    @Test
    @DisplayName("a v1 snapshot whose calls links LACK both keys still loads, and its hops fail open")
    void preFeatureSnapshotStillLoadsAndFailsOpen() throws Exception {
        // This is the disk half of SC-010. A snapshot written before the mint carries no facet keys at all;
        // it must load without error and its hops must survive the default walk.
        GraphSnapshot pre343 = snapshot(List.of(
                unlabelled("m:Old", "m:Subject"),
                directMust("m:New", "m:Subject")));

        Path file = tempDir.resolve("pre-343.json");
        new GraphSnapshotStore().save(file, pre343);
        GraphSnapshot loaded = new GraphSnapshotStore().load(file);

        assertThat(fieldsOf(loaded, "m:Old")).doesNotContainKey("invocationForm")
                .doesNotContainKey("targetResolution");
        assertThat(ids(new GraphTraversalService().findImpacted(loaded, "m:Subject", 1, null,
                CallsFacetPolicy.defaults())))
                .as("an unlabelled hop from a pre-feature snapshot is kept, never read as not-must")
                .containsExactlyInAnyOrder("m:Old", "m:New");
    }

    @Test
    @DisplayName("GRAPH_SNAPSHOT_V1 does NOT move — bumping it would fail-close every existing snapshot")
    void snapshotSchemaVersionDoesNotMove() {
        // Deliberately a pin, not an incidental. The Lucene VERSION moves (that is the rebuild trigger);
        // this one must not, because link `fields` is a free Map and extra keys need no format change,
        // while a bump would reject the very snapshots SC-010 requires to keep loading.
        assertThat(GraphSnapshotSchemaVersions.GRAPH_SNAPSHOT_V1).isEqualTo("graph-snapshot.v1");
    }

    private static java.util.Map<String, Object> fieldsOf(GraphSnapshot snapshot, String sourceId) {
        for (Link link : snapshot.linksTo("m:Subject")) {
            if (link.sourceId().equals(sourceId)) {
                return link.fields();
            }
        }
        throw new AssertionError("no link from " + sourceId);
    }

    private static List<String> ids(ImpactTraversalResult result) {
        return result.hops().stream().map(ImpactHop::artifactId).toList();
    }
}
