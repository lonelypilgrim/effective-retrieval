package io.effective.retrieval.core.runtime.context;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 180 — boundary + filter + fan-out cases at the assembler level: allowedKinds positive filter,
 * per-kind fan-out cap, the 2-hop depth bound, maxRelationshipPaths=0, and intent-policy edge exclusion.
 */
class RelatedContextAssemblerBoundaryTest {

    private static final String GEN = "gen-bound";

    private static Artifact art(String id, String kind) {
        Evidence ev = new Evidence("java-source", "src/x.java", 1, 2, "c", "declaration", Confidence.EXACT);
        String name = id.substring(id.indexOf(':') + 1);
        return new Artifact(id, kind, "root", name, id, "summary", "", "src/x.java", Map.of(), "java-source",
                GEN, List.of(ev));
    }

    private static Link calls(String n, String from, String to) {
        return new Link(n, from, to, "calls", Confidence.EXACT, "calls", Map.of(), "java-source", GEN,
                List.of(new Evidence("java-source", "src/x.java", 1, 1, "e", "calls", Confidence.EXACT)));
    }

    private RelatedContextAssembler assembler(GraphSnapshot snapshot, String seedId) {
        return new RelatedContextAssembler(
                (q, max, kinds) -> RelatedContextAssembler.SeedSearchHits.passThrough(
                        List.of(RankedResult.exact(seedId, seedId, 1))),
                snapshot, null, new RelatedExpansionPolicy(), GEN, "index:" + GEN + ":" + GEN, "FRESH");
    }

    @Test
    void expansionStopsAtTwoHops() {
        // seed → h1 → h2 → h3 (h3 is at hop 3, must NOT appear).
        String seed = "java.method:a.A#m0()";
        List<Artifact> arts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        arts.add(art(seed, "java.method"));
        String prev = seed;
        for (int i = 1; i <= 3; i++) {
            String id = "java.method:a.A#m" + i + "()";
            arts.add(art(id, "java.method"));
            links.add(calls("l" + i, prev, id));
            prev = id;
        }
        GraphSnapshot snapshot = new GraphSnapshotStore().build(GEN, GEN, arts, links);
        RelatedContextResponse r = assembler(snapshot, seed)
                .assemble(RelatedContextRequest.builder("understand m0").build());
        List<String> ids = r.rankedResources().stream().map(RankedResource::artifactId).toList();
        assertThat(ids).contains("java.method:a.A#m1()", "java.method:a.A#m2()");
        assertThat(ids).doesNotContain("java.method:a.A#m3()"); // hop 3 is beyond MAX_DEPTH=2
    }

    @Test
    void perKindCapBoundsAHighFanOutHub() {
        // seed calls 30 methods at hop 1; the per-kind cap (12 for java.method) bounds them.
        String seed = "java.method:a.Hub#fanout()";
        List<Artifact> arts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        arts.add(art(seed, "java.method"));
        for (int i = 0; i < 30; i++) {
            String id = "java.method:a.Callee" + i + "#m()";
            arts.add(art(id, "java.method"));
            links.add(calls("l" + i, seed, id));
        }
        GraphSnapshot snapshot = new GraphSnapshotStore().build(GEN, GEN, arts, links);
        RelatedContextResponse r = assembler(snapshot, seed)
                .assemble(RelatedContextRequest.builder("understand fanout").maxArtifacts(100).build());
        long callees = r.rankedResources().stream()
                .filter(res -> !res.artifactId().equals(seed)).count();
        // bounded by the per-kind cap (12), not the full 30.
        assertThat(callees).isLessThanOrEqualTo(12);
        // the seed still ranks #1.
        assertThat(r.rankedResources().get(0).artifactId()).isEqualTo(seed);
    }

    @Test
    void allowedKindsPositiveFilterRetainsOnlyTheAllowedKindPlusTheSeed() {
        String seed = "java.method:a.A#m()";
        String clazz = "java.class:a.A";
        String table = "db.table:t";
        List<Artifact> arts = List.of(art(seed, "java.method"), art(clazz, "java.class"), art(table, "db.table"));
        List<Link> links = new ArrayList<>(List.of(
                new Link("l1", seed, clazz, "declares", Confidence.EXACT, "declares", Map.of(), "java-source",
                        GEN, List.of(new Evidence("java-source", "x", 1, 1, "e", "declares", Confidence.EXACT))),
                new Link("l2", seed, table, "writes", Confidence.INFERRED, "writes", Map.of(), "java-source",
                        GEN, List.of(new Evidence("java-source", "x", 1, 1, "e", "writes", Confidence.INFERRED)))));
        GraphSnapshot snapshot = new GraphSnapshotStore().build(GEN, GEN, arts, links);
        RelatedContextResponse r = assembler(snapshot, seed)
                .assemble(RelatedContextRequest.builder("understand m")
                        .allowedKinds(List.of("java.method", "db.table")).build());
        List<String> kinds = r.rankedResources().stream().map(RankedResource::kind).toList();
        assertThat(kinds).doesNotContain("java.class"); // not in allowedKinds
        assertThat(r.rankedResources().get(0).artifactId()).isEqualTo(seed); // seed always survives
    }

    @Test
    void maxRelationshipPathsZeroYieldsNoPaths() {
        String seed = "java.method:a.A#m()";
        String clazz = "java.class:a.A";
        List<Artifact> arts = List.of(art(seed, "java.method"), art(clazz, "java.class"));
        List<Link> links = List.of(new Link("l1", clazz, seed, "declares", Confidence.EXACT, "declares",
                Map.of(), "java-source", GEN,
                List.of(new Evidence("java-source", "x", 1, 1, "e", "declares", Confidence.EXACT))));
        GraphSnapshot snapshot = new GraphSnapshotStore().build(GEN, GEN, arts, links);
        RelatedContextResponse r = assembler(snapshot, seed)
                .assemble(RelatedContextRequest.builder("understand m").maxRelationshipPaths(0).build());
        assertThat(r.relationshipPaths()).isEmpty();
    }

    @Test
    void anUnfollowedEdgeTypeIsNotExpanded() {
        // `aggregates` (a maven build edge) is NOT in either intent policy → not expanded.
        String seed = "java.method:a.A#m()";
        String other = "java.method:a.B#n()";
        List<Artifact> arts = List.of(art(seed, "java.method"), art(other, "java.method"));
        List<Link> links = List.of(new Link("l1", seed, other, "aggregates", Confidence.EXACT, "aggregates",
                Map.of(), "maven", GEN,
                List.of(new Evidence("maven", "pom.xml", 1, 1, "e", "aggregates", Confidence.EXACT))));
        GraphSnapshot snapshot = new GraphSnapshotStore().build(GEN, GEN, arts, links);
        RelatedContextResponse r = assembler(snapshot, seed)
                .assemble(RelatedContextRequest.builder("understand m").build());
        assertThat(r.rankedResources().stream().map(RankedResource::artifactId).toList())
                .doesNotContain(other); // the aggregates edge was not followed
    }
}
