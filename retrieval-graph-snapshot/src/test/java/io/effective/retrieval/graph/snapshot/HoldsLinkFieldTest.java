package io.effective.retrieval.graph.snapshot;

import static io.effective.retrieval.graph.snapshot.testutil.MigrationFixtures.artifact;
import static io.effective.retrieval.graph.snapshot.testutil.MigrationFixtures.link;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.LinkFacetFields;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 493 (research R1, R12; spec FR-005): a snapshot says whether any stored link's fields carry a key, so a
 * bounded read path can ask "does this index carry type-reference links (the {@code sites} facet)?" without a
 * per-request disk read, and without core naming any plugin link type.
 */
class HoldsLinkFieldTest {

    private static final String GEN = "493-holds-link-field";
    private final GraphSnapshotStore store = new GraphSnapshotStore();

    private GraphSnapshot snapshot(List<Link> links) {
        List<Artifact> artifacts = List.of(artifact("java.class:A"), artifact("java.class:B"),
                artifact("java.class:C"));
        return store.build(GEN, GEN, artifacts, links);
    }

    private static Link withFields(String source, String target, String type, Map<String, Object> fields) {
        Link base = link(source, target, type);
        return new Link(base.id(), source, target, type, Confidence.EXACT, base.reason(), fields, base.producer(),
                base.generationId(), base.evidence());
    }

    private static Link facet(String source, String target, String type) {
        return withFields(source, target, type, Map.of(LinkFacetFields.SITES, List.of("field"),
                LinkFacetFields.DEFAULT_WALK, LinkFacetFields.DEFAULT_WALK_LEAF));
    }

    @Test
    void holdsExactlyTheKeysOfItsStoredLinksFields() {
        GraphSnapshot snap = snapshot(List.of(
                link("java.class:A", "java.class:B", "extends"),
                facet("java.class:A", "java.class:C", "x.uses")));

        assertThat(snap.holdsLinkField(LinkFacetFields.SITES)).isTrue();
        assertThat(snap.holdsLinkField(LinkFacetFields.DEFAULT_WALK)).isTrue();
        assertThat(snap.holdsLinkField(LinkFacetFields.MEMBERS)).isFalse();
        assertThat(snap.holdsLinkField("SITES")).as("keys are exact strings").isFalse();
        assertThat(snap.holdsLinkField(null)).isFalse();
        assertThat(snap.holdsLinkField("")).isFalse();
        assertThat(snap.holdsLinkField(" ")).isFalse();
    }

    /** The answer is the field, never the link type: a link of the producer's type without the key is not held. */
    @Test
    void theLinkTypeAloneDoesNotCount() {
        GraphSnapshot snap = snapshot(List.of(
                link("java.class:A", "java.class:B", "references_type"),
                withFields("java.class:B", "java.class:C", "calls", Map.of("count", 2))));

        assertThat(snap.holdsLinkField(LinkFacetFields.SITES)).isFalse();
        assertThat(snap.holdsLinkField("count")).isTrue();
    }

    @Test
    void anEmptySnapshotHoldsNoField() {
        GraphSnapshot snap = snapshot(List.of());

        assertThat(snap.holdsLinkField(LinkFacetFields.SITES)).isFalse();
    }

    /** A dangling link is not stored, so its fields are not held either. */
    @Test
    void aDroppedDanglingLinkDoesNotCount() {
        GraphSnapshot snap = snapshot(List.of(
                facet("java.class:A", "java.class:Missing", "references_type"),
                link("java.class:A", "java.class:B", "calls")));

        assertThat(snap.linkCount()).isEqualTo(1);
        assertThat(snap.holdsLinkField(LinkFacetFields.SITES)).isFalse();
    }

    @Test
    void aSavedAndLoadedSnapshotAnswersTheSame(@TempDir Path dir) {
        GraphSnapshot snap = snapshot(List.of(
                facet("java.class:A", "java.class:B", "references_type"),
                link("java.class:B", "java.class:C", "implements")));
        Path file = dir.resolve("graph-snapshot.json");
        store.save(file, snap);

        GraphSnapshot loaded = new GraphSnapshotStore().load(file);

        assertThat(loaded.holdsLinkField(LinkFacetFields.SITES)).isTrue();
        assertThat(loaded.holdsLinkField(LinkFacetFields.MEMBERS)).isFalse();
    }

    /** The interface default is "not held": a snapshot that cannot answer reports the advisory, never a claim. */
    @Test
    void theInterfaceDefaultIsFalse() {
        GraphSnapshot bare = new GraphSnapshot() {
            @Override public String schemaVersion() { return "v1"; }
            @Override public String artifactGenerationId() { return GEN; }
            @Override public String graphGenerationId() { return GEN; }
            @Override public long artifactCount() { return 0; }
            @Override public long linkCount() { return 1; }
            @Override public Optional<Artifact> artifact(String id) { return Optional.empty(); }
            @Override public boolean exists(String id) { return false; }
            @Override public Iterable<Artifact> artifacts() { return List.of(); }
            @Override public Iterable<String> neighborsOut(String id) { return List.of(); }
            @Override public Iterable<String> neighborsIn(String id) { return List.of(); }
            @Override public Iterable<Link> linksFrom(String id) { return List.of(); }
            @Override public Iterable<Link> linksTo(String id) { return List.of(); }
            @Override public Iterable<Link> linksUnboundedScan() {
                return List.of(facet("java.class:A", "java.class:B", "references_type"));
            }
        };

        assertThat(bare.holdsLinkField(LinkFacetFields.SITES)).isFalse();
    }
}
