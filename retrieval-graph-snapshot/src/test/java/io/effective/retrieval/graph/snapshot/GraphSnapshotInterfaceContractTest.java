package io.effective.retrieval.graph.snapshot;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.GraphSnapshotSchemaVersions;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.LinkFacetFields;
import io.effective.retrieval.graph.snapshot.testutil.MigrationFixtures;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 055 task T007 (SC-005 / FR-002..FR-012).
 *
 * <p>Parameterized contract test for the {@link GraphSnapshot} interface. Each
 * parameterization supplies a fresh {@code Supplier<GraphSnapshot>} that builds
 * a deterministic 5-node/7-edge graph (via {@link MigrationFixtures#sampleInMemorySnapshot()})
 * or a purpose-built fixture for edge-case methods.
 *
 * <p>Today the parameter set is {@code {InMemoryGraphSnapshot}}. A future backend
 * (e.g., {@code MmapGraphSnapshot}) is a one-line registration in the
 * {@link #implementations()} provider method — that is the architectural payoff
 * of Feature 055.
 *
 * <p>Coverage:
 * <ul>
 *   <li>Unknown-id matrix (FR-005)</li>
 *   <li>Null/empty-id matrix (FR-006, FR-007)</li>
 *   <li>Triple-way consistency: {@code exists(id) ↔ artifact(id).isPresent() ↔ artifacts()} contains exactly one match</li>
 *   <li>{@code neighborsOut(id)} and {@code linksFrom(id)} target-id multisets agree</li>
 *   <li>Reverse-adjacency symmetry</li>
 *   <li>Orphan artifact visibility</li>
 *   <li>{@code schemaVersion()} returns {@link GraphSnapshotSchemaVersions#GRAPH_SNAPSHOT_V1}</li>
 *   <li>{@code artifactCount()} matches iterated count</li>
 *   <li>{@code linkCount()} matches {@code linksUnboundedScan()} iterated count</li>
 * </ul>
 */
class GraphSnapshotInterfaceContractTest {

    /**
     * Registry of all known {@link GraphSnapshot} implementations. Future backends
     * register here as a one-line addition — that is the T007 demonstration of
     * the US-1 architectural payoff.
     */
    static Stream<Arguments> implementations() {
        return Stream.of(
                Arguments.of("InMemoryGraphSnapshot", (Supplier<GraphSnapshot>) MigrationFixtures::sampleInMemorySnapshot)
        );
    }

    // ===== Feature 493 (research R1, R12): link-field presence =====

    @ParameterizedTest(name = "[{0}] holdsLinkField answers for stored link fields only")
    @MethodSource("implementations")
    void holdsLinkFieldAnswersForStoredFieldsOnly(String name, Supplier<GraphSnapshot> factory) {
        GraphSnapshot snap = factory.get();

        assertThat(snap.linkCount()).as("the sample has links, none with fields").isPositive();
        assertThat(snap.holdsLinkField(LinkFacetFields.SITES)).isFalse();
        assertThat(snap.holdsLinkField(LinkFacetFields.DEFAULT_WALK)).isFalse();
        assertThat(snap.holdsLinkField(null)).isFalse();
        assertThat(snap.holdsLinkField("")).isFalse();
    }

    // ===== Unknown-id matrix (FR-005) =====

    @ParameterizedTest(name = "[{0}] linksFrom(unknown) returns empty iterable")
    @MethodSource("implementations")
    void linksFromUnknownIdReturnsEmptyIterable(String name, Supplier<GraphSnapshot> factory) {
        GraphSnapshot snap = factory.get();

        Iterable<Link> result = snap.linksFrom("unknown::does-not-exist");

        assertThat(result).as("linksFrom(unknownId) must return empty Iterable, never null").isNotNull();
        assertThat(result.iterator().hasNext())
                .as("linksFrom(unknownId) must return empty Iterable (no elements)").isFalse();
    }

    @ParameterizedTest(name = "[{0}] linksTo(unknown) returns empty iterable")
    @MethodSource("implementations")
    void linksToUnknownIdReturnsEmptyIterable(String name, Supplier<GraphSnapshot> factory) {
        GraphSnapshot snap = factory.get();

        Iterable<Link> result = snap.linksTo("unknown::does-not-exist");

        assertThat(result).as("linksTo(unknownId) must return empty Iterable, never null").isNotNull();
        assertThat(result.iterator().hasNext())
                .as("linksTo(unknownId) must return empty Iterable (no elements)").isFalse();
    }

    @ParameterizedTest(name = "[{0}] neighborsOut(unknown) returns empty iterable")
    @MethodSource("implementations")
    void neighborsOutUnknownIdReturnsEmptyIterable(String name, Supplier<GraphSnapshot> factory) {
        GraphSnapshot snap = factory.get();

        Iterable<String> result = snap.neighborsOut("unknown::does-not-exist");

        assertThat(result).as("neighborsOut(unknownId) must return empty Iterable, never null").isNotNull();
        assertThat(result.iterator().hasNext())
                .as("neighborsOut(unknownId) must return empty Iterable (no elements)").isFalse();
    }

    @ParameterizedTest(name = "[{0}] neighborsIn(unknown) returns empty iterable")
    @MethodSource("implementations")
    void neighborsInUnknownIdReturnsEmptyIterable(String name, Supplier<GraphSnapshot> factory) {
        GraphSnapshot snap = factory.get();

        Iterable<String> result = snap.neighborsIn("unknown::does-not-exist");

        assertThat(result).as("neighborsIn(unknownId) must return empty Iterable, never null").isNotNull();
        assertThat(result.iterator().hasNext())
                .as("neighborsIn(unknownId) must return empty Iterable (no elements)").isFalse();
    }

    // ===== Null/empty-id matrix (FR-006, FR-007) =====

    @ParameterizedTest(name = "[{0}] artifact(null) returns Optional.empty")
    @MethodSource("implementations")
    void artifactNullReturnsEmpty(String name, Supplier<GraphSnapshot> factory) {
        GraphSnapshot snap = factory.get();

        Optional<Artifact> result = snap.artifact(null);

        assertThat(result).as("artifact(null) must return Optional.empty, never null or throw").isEmpty();
    }

    @ParameterizedTest(name = "[{0}] artifact('') returns Optional.empty")
    @MethodSource("implementations")
    void artifactEmptyStringReturnsEmpty(String name, Supplier<GraphSnapshot> factory) {
        GraphSnapshot snap = factory.get();

        Optional<Artifact> result = snap.artifact("");

        assertThat(result).as("artifact(\"\") must return Optional.empty, never null or throw").isEmpty();
    }

    @ParameterizedTest(name = "[{0}] artifact(unknown) returns Optional.empty")
    @MethodSource("implementations")
    void artifactUnknownIdReturnsEmpty(String name, Supplier<GraphSnapshot> factory) {
        GraphSnapshot snap = factory.get();

        Optional<Artifact> result = snap.artifact("unknown::does-not-exist");

        assertThat(result).as("artifact(unknownId) must return Optional.empty").isEmpty();
    }

    @ParameterizedTest(name = "[{0}] exists(null) returns false")
    @MethodSource("implementations")
    void existsNullReturnsFalse(String name, Supplier<GraphSnapshot> factory) {
        GraphSnapshot snap = factory.get();

        assertThat(snap.exists(null)).as("exists(null) must return false, never throw").isFalse();
    }

    @ParameterizedTest(name = "[{0}] exists('') returns false")
    @MethodSource("implementations")
    void existsEmptyStringReturnsFalse(String name, Supplier<GraphSnapshot> factory) {
        GraphSnapshot snap = factory.get();

        assertThat(snap.exists("")).as("exists(\"\") must return false, never throw").isFalse();
    }

    @ParameterizedTest(name = "[{0}] exists(unknown) returns false")
    @MethodSource("implementations")
    void existsUnknownIdReturnsFalse(String name, Supplier<GraphSnapshot> factory) {
        GraphSnapshot snap = factory.get();

        assertThat(snap.exists("unknown::does-not-exist"))
                .as("exists(unknownId) must return false").isFalse();
    }

    // ===== Triple-way consistency (FR-002) =====

    @ParameterizedTest(name = "[{0}] exists, artifact, and artifacts() are consistent for every id")
    @MethodSource("implementations")
    void existsArtifactAndArtifactsIterationAreConsistent(String name, Supplier<GraphSnapshot> factory) {
        GraphSnapshot snap = factory.get();

        // Collect all ids from artifacts() iteration
        List<String> iteratedIds = new ArrayList<>();
        for (Artifact a : snap.artifacts()) {
            iteratedIds.add(a.id());
        }

        // For each iterated id: exists must be true, artifact must be present
        for (String id : iteratedIds) {
            assertThat(snap.exists(id))
                    .as("exists(%s) must be true for id found via artifacts() iteration", id)
                    .isTrue();
            assertThat(snap.artifact(id))
                    .as("artifact(%s) must be present for id found via artifacts() iteration", id)
                    .isPresent();
        }

        // Each id appears exactly once in artifacts() iteration
        assertThat(iteratedIds).doesNotHaveDuplicates();

        // artifactCount() matches
        assertThat(snap.artifactCount())
                .as("artifactCount() must equal number of artifacts iterated via artifacts()")
                .isEqualTo(iteratedIds.size());
    }

    // ===== neighborsOut vs linksFrom multiset agreement (FR-002) =====

    @ParameterizedTest(name = "[{0}] neighborsOut and linksFrom target-ids agree as multisets")
    @MethodSource("implementations")
    void neighborsOutAndLinksFromTargetIdsAgreeAsMultisets(String name, Supplier<GraphSnapshot> factory) {
        GraphSnapshot snap = factory.get();

        for (Artifact artifact : snap.artifacts()) {
            String id = artifact.id();

            List<String> fromNeighbors = new ArrayList<>();
            for (String n : snap.neighborsOut(id)) {
                fromNeighbors.add(n);
            }

            List<String> fromLinks = new ArrayList<>();
            for (Link link : snap.linksFrom(id)) {
                fromLinks.add(link.targetId());
            }

            // Sort both to compare as multisets (order within may differ by impl)
            List<String> sortedNeighbors = fromNeighbors.stream().sorted().toList();
            List<String> sortedLinks = fromLinks.stream().sorted().toList();

            assertThat(sortedNeighbors)
                    .as("neighborsOut(%s) and linksFrom(%s).targetId() must agree as multisets", id, id)
                    .isEqualTo(sortedLinks);
        }
    }

    // ===== Reverse-adjacency symmetry (FR-008) =====

    @ParameterizedTest(name = "[{0}] reverse-adjacency symmetry: neighborsOut/In are mirrors")
    @MethodSource("implementations")
    void reverseAdjacencySymmetry(String name, Supplier<GraphSnapshot> factory) {
        GraphSnapshot snap = factory.get();

        // For every src → dst relationship, neighborsIn(dst) must contain src
        for (Artifact src : snap.artifacts()) {
            for (String dst : snap.neighborsOut(src.id())) {
                List<String> incomingOfDst = new ArrayList<>();
                for (String inNeighbor : snap.neighborsIn(dst)) {
                    incomingOfDst.add(inNeighbor);
                }
                assertThat(incomingOfDst)
                        .as("For edge %s → %s: neighborsIn(%s) must contain %s",
                                src.id(), dst, dst, src.id())
                        .contains(src.id());
            }
        }
    }

    // ===== Orphan artifact visibility (FR-008 / edge-case) =====

    @ParameterizedTest(name = "[{0}] orphan artifact is visible via exists/artifact but has empty adjacency")
    @MethodSource("implementations")
    void orphanArtifactIsVisibleButHasEmptyAdjacency(String name, Supplier<GraphSnapshot> factory) {
        // Build a custom graph with one orphan artifact (no incident edges)
        GraphSnapshot snap = InMemoryGraphSnapshot.builder()
                .artifactGenerationId("orphan-test")
                .graphGenerationId("orphan-test")
                .addArtifact(MigrationFixtures.artifact("java.class:Orphan"))
                .addArtifact(MigrationFixtures.artifact("java.class:Connected"))
                .addLink(MigrationFixtures.link("java.class:Connected", "java.class:Connected", "self"))
                .build();

        // Orphan is visible via exists and artifact
        assertThat(snap.exists("java.class:Orphan"))
                .as("exists(orphanId) must return true").isTrue();
        assertThat(snap.artifact("java.class:Orphan"))
                .as("artifact(orphanId) must be present").isPresent();

        // Orphan appears in artifacts() iteration
        List<String> iteratedIds = new ArrayList<>();
        for (Artifact a : snap.artifacts()) {
            iteratedIds.add(a.id());
        }
        assertThat(iteratedIds).as("artifacts() must include orphan artifact id").contains("java.class:Orphan");

        // Orphan has empty adjacency
        assertThat(snap.neighborsOut("java.class:Orphan").iterator().hasNext())
                .as("neighborsOut(orphanId) must be empty").isFalse();
        assertThat(snap.neighborsIn("java.class:Orphan").iterator().hasNext())
                .as("neighborsIn(orphanId) must be empty").isFalse();
        assertThat(snap.linksFrom("java.class:Orphan").iterator().hasNext())
                .as("linksFrom(orphanId) must be empty").isFalse();
        assertThat(snap.linksTo("java.class:Orphan").iterator().hasNext())
                .as("linksTo(orphanId) must be empty").isFalse();
    }

    // ===== Schema version (FR-017) =====

    @ParameterizedTest(name = "[{0}] schemaVersion returns GRAPH_SNAPSHOT_V1")
    @MethodSource("implementations")
    void schemaVersionReturnsV1(String name, Supplier<GraphSnapshot> factory) {
        GraphSnapshot snap = factory.get();

        assertThat(snap.schemaVersion())
                .as("schemaVersion() must return GraphSnapshotSchemaVersions.GRAPH_SNAPSHOT_V1")
                .isEqualTo(GraphSnapshotSchemaVersions.GRAPH_SNAPSHOT_V1);
    }

    // ===== artifactCount() consistency (FR-002) =====

    @ParameterizedTest(name = "[{0}] artifactCount equals iterated artifacts count")
    @MethodSource("implementations")
    void artifactCountEqualsIteratedCount(String name, Supplier<GraphSnapshot> factory) {
        GraphSnapshot snap = factory.get();

        long iteratedCount = StreamSupport.stream(snap.artifacts().spliterator(), false).count();

        assertThat(snap.artifactCount())
                .as("artifactCount() must equal count via for-each on artifacts()")
                .isEqualTo(iteratedCount);
    }

    // ===== linkCount() consistency (FR-002) =====

    @ParameterizedTest(name = "[{0}] linkCount equals linksUnboundedScan iterated count")
    @MethodSource("implementations")
    void linkCountEqualsLinksUnboundedScanCount(String name, Supplier<GraphSnapshot> factory) {
        GraphSnapshot snap = factory.get();

        long iteratedCount = StreamSupport.stream(snap.linksUnboundedScan().spliterator(), false).count();

        assertThat(snap.linkCount())
                .as("linkCount() must equal count via for-each on linksUnboundedScan()")
                .isEqualTo(iteratedCount);
    }

    // ===== sampleInMemorySnapshot structural sanity =====

    @ParameterizedTest(name = "[{0}] sampleInMemorySnapshot has 5 artifacts and 7 links")
    @MethodSource("implementations")
    void sampleSnapshotHas5NodesAnd7Edges(String name, Supplier<GraphSnapshot> factory) {
        GraphSnapshot snap = factory.get();

        assertThat(snap.artifactCount()).as("sample snapshot must have 5 artifacts").isEqualTo(5);
        assertThat(snap.linkCount()).as("sample snapshot must have 7 links").isEqualTo(7);
    }
}
