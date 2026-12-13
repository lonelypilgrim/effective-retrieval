package io.effective.retrieval.core.runtime.context;

import static io.effective.retrieval.core.runtime.context.Packet501Fixture.BASE;
import static io.effective.retrieval.core.runtime.context.Packet501Fixture.CLIENT_GO;
import static io.effective.retrieval.core.runtime.context.Packet501Fixture.IMPL1;
import static io.effective.retrieval.core.runtime.context.Packet501Fixture.IMPL2;
import static io.effective.retrieval.core.runtime.context.Packet501Fixture.IMPL3;
import static io.effective.retrieval.core.runtime.context.Packet501Fixture.MODE;
import static io.effective.retrieval.core.runtime.context.Packet501Fixture.SHAPE;
import static io.effective.retrieval.core.runtime.context.Packet501Fixture.SHAPE_AREA;
import static io.effective.retrieval.core.runtime.context.Packet501Fixture.WIDE;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/**
 * Feature 501 (TQ-003, T007): every branch of the walk under java-source's three declarations, on the shared
 * fixture. Walk assertions are whole {@code id -> "minHop [reasons]"} maps straight off the graph; packet
 * assertions are the whole served list with its {@code whyRelated}, and whole relationship paths with the
 * evidence each ref resolves to.
 */
class RelatedContextGraph501Test {

    private static final RelatedExpansionPolicy NONE = new RelatedExpansionPolicy();
    private static final RelatedExpansionPolicy DECLARED = RelatedExpansionPolicy501Test.declaredPolicy();

    private static Map<String, String> walk(GraphSnapshot snapshot, RelatedExpansionPolicy policy,
                                            RelatedIntent intent, String seed) {
        Map<String, RelatedContextCandidate> byId = new LinkedHashMap<>();
        byId.put(seed, new RelatedContextCandidate(snapshot.artifact(seed).orElseThrow(), true, 0));
        new RelatedContextGraph(snapshot, policy, new RelatedContextScorer(), intent).expand(byId);
        Map<String, String> out = new TreeMap<>();
        byId.forEach((id, candidate) -> out.put(id, candidate.minHop() + " " + candidate.relationshipReasons()));
        return out;
    }

    private static Map<String, String> walk(RelatedExpansionPolicy policy, RelatedIntent intent, String seed) {
        return walk(Packet501Fixture.snapshot(), policy, intent, seed);
    }

    private static RelatedContextResponse modify(RelatedExpansionPolicy policy, String seed) {
        return Packet501Fixture.assemble(Packet501Fixture.snapshot(), policy,
                Packet501Fixture.request(RelatedIntent.MODIFY, seed, 32768));
    }

    private static List<String> served(RelatedContextResponse response) {
        return response.rankedResources().stream().map(r -> r.artifactId() + " " + r.whyRelated()).toList();
    }

    /**
     * Each path as {@code source -type-> target} with the source path and line every evidence ref resolves to.
     * The fixture's link evidence paths are {@code src/<package>.java} (the master goldens were captured with
     * them); the line is what tells two links apart.
     */
    private static List<String> paths(RelatedContextResponse response) {
        Map<String, EvidenceRecord> evidence = new LinkedHashMap<>();
        response.evidencePacket().forEach(record -> evidence.put(record.id(), record));
        List<String> out = new ArrayList<>();
        for (RelationshipPath path : response.relationshipPaths()) {
            assertThat(path.path()).hasSize(1);
            PathHop hop = path.path().get(0);
            List<String> refs = hop.evidenceRefs().stream()
                    .map(id -> evidence.get(id).sourcePath() + ":" + evidence.get(id).lineStart()).toList();
            out.add(hop.sourceId() + " -" + hop.linkType() + "-> " + hop.targetId() + " " + refs);
        }
        return out;
    }

    @Test
    void eachDeclaredTypeAdmitsTheSeedsIncomingDependentsUnderModify() {
        assertThat(walk(DECLARED, RelatedIntent.MODIFY, SHAPE)).containsExactlyEntriesOf(new TreeMap<>(Map.of(
                SHAPE, "0 []",
                SHAPE_AREA, "1 [declares from p.Shape]",
                "test.junit.method:t.ShapeTest#area()", "1 [tests to p.Shape]",
                IMPL1, "1 [implements to p.Shape]",
                "java.class:q.Impl2", "1 [implements to p.Shape]",
                // q.Impl1 is a leaf (FR-005): only `implements` reached it, so its member q.Impl1#area() is not
                // walked at hop 2.
                "java.class:q.Impl3", "1 [implements to p.Shape]")));
        assertThat(walk(DECLARED, RelatedIntent.MODIFY, BASE)).containsExactlyEntriesOf(new TreeMap<>(Map.of(
                BASE, "0 []",
                "java.class:q.Sub", "1 [extends to p.Base]")));
        // q.Unused (import-only), p.ModeHelper (same file as p.Mode) and r.UsesHolder (a dependent of q.Holder)
        // are absent; q.Blank has a blank location, which never counts as the same file.
        assertThat(walk(DECLARED, RelatedIntent.MODIFY, MODE)).containsExactlyEntriesOf(new TreeMap<>(Map.of(
                MODE, "0 []",
                // q.Holder is a leaf: its own `calls` is not walked, so p.Mode#values() keeps master's reasons, while
                // q.Holder still accrues the hop-2 reason p.Mode#values()'s incoming scan gives it.
                "java.method:p.Mode#values()", "1 [declares from p.Mode, calls from r.Client#go()]",
                CLIENT_GO, "1 [calls to p.Mode, calls to p.Mode#values()]",
                "java.class:q.Holder", "1 [references_type to p.Mode, calls to p.Mode#values()]",
                "java.class:q.Infer", "1 [references_type to p.Mode]",
                "java.class:q.Blank", "1 [references_type to p.Mode]")));
    }

    @Test
    void withoutDeclarationsTheSameSeedsWalkAsOnMaster() {
        assertThat(walk(NONE, RelatedIntent.MODIFY, SHAPE)).containsExactlyEntriesOf(new TreeMap<>(Map.of(
                SHAPE, "0 []",
                SHAPE_AREA, "1 [declares from p.Shape]",
                "test.junit.method:t.ShapeTest#area()", "1 [tests to p.Shape]")));
        assertThat(walk(NONE, RelatedIntent.MODIFY, BASE)).containsExactlyEntriesOf(Map.of(BASE, "0 []"));
        assertThat(walk(NONE, RelatedIntent.MODIFY, MODE)).containsExactlyEntriesOf(new TreeMap<>(Map.of(
                MODE, "0 []",
                "java.method:p.Mode#values()", "1 [declares from p.Mode, calls from r.Client#go()]",
                CLIENT_GO, "1 [calls to p.Mode, calls to p.Mode#values()]",
                "java.class:q.Holder", "2 [calls to p.Mode#values()]")));
    }

    @Test
    void understandNeverWalksADeclaredType() {
        for (String seed : List.of(SHAPE, BASE, MODE, WIDE, IMPL1)) {
            assertThat(walk(DECLARED, RelatedIntent.UNDERSTAND, seed)).as(seed)
                    .containsExactlyEntriesOf(walk(NONE, RelatedIntent.UNDERSTAND, seed));
        }
        assertThat(walk(DECLARED, RelatedIntent.UNDERSTAND, SHAPE)).containsExactlyEntriesOf(new TreeMap<>(Map.of(
                SHAPE, "0 []", SHAPE_AREA, "1 [declares from p.Shape]")));
    }

    @Test
    void aDeclaredIncomingTypeIsNotWalkedOutgoing() {
        // q.Impl1 implements p.Shape: the seed's own supertype is not a dependent. Its baseline outgoing
        // `declares` is still walked, and q.Impl2, which references q.Impl1, is a dependent.
        assertThat(walk(DECLARED, RelatedIntent.MODIFY, IMPL1)).containsExactlyEntriesOf(new TreeMap<>(Map.of(
                IMPL1, "0 []",
                "java.method:q.Impl1#area()", "1 [declares from q.Impl1]",
                "java.class:q.Impl2", "1 [references_type to q.Impl1]")));
    }

    @Test
    void aDeclaredOnlyDependentIsALeafUnlessABaselineLinkAlsoReachesItAtTheSameHop() {
        // q.Impl2 also calls p.Shape (`calls` sorts before `implements`); q.Impl3 also tests it (`tests` sorts after):
        // each is promoted whichever visit comes first, and its member is walked at hop 2. q.Impl1 stays a leaf.
        String impl2Area = "java.method:q.Impl2#area()";
        String impl3Area = "java.method:q.Impl3#area()";
        List<Artifact> artifacts = new ArrayList<>(Packet501Fixture.artifacts());
        artifacts.add(Packet501Fixture.artifact(impl2Area, "q/Impl2.java"));
        artifacts.add(Packet501Fixture.artifact(impl3Area, "q/Impl3.java"));
        List<Link> links = new ArrayList<>(Packet501Fixture.links());
        links.add(Packet501Fixture.link(IMPL2, SHAPE, "calls", 20));
        links.add(Packet501Fixture.link(IMPL3, SHAPE, "tests", 21));
        links.add(Packet501Fixture.link(IMPL2, impl2Area, "declares", 22));
        links.add(Packet501Fixture.link(IMPL3, impl3Area, "declares", 23));
        GraphSnapshot snapshot = Packet501Fixture.snapshot(artifacts, links);

        assertThat(walk(snapshot, DECLARED, RelatedIntent.MODIFY, SHAPE)).containsExactlyEntriesOf(new TreeMap<>(Map.of(
                SHAPE, "0 []",
                SHAPE_AREA, "1 [declares from p.Shape]",
                "test.junit.method:t.ShapeTest#area()", "1 [tests to p.Shape]",
                IMPL1, "1 [implements to p.Shape]",
                IMPL2, "1 [calls to p.Shape, implements to p.Shape]",
                IMPL3, "1 [implements to p.Shape, tests to p.Shape]",
                impl2Area, "2 [declares from q.Impl2]",
                impl3Area, "2 [declares from q.Impl3]")));
        // Without declarations the two baseline links admit and expand the same classes, exactly as on master.
        assertThat(walk(snapshot, NONE, RelatedIntent.MODIFY, SHAPE)).containsExactlyEntriesOf(new TreeMap<>(Map.of(
                SHAPE, "0 []",
                SHAPE_AREA, "1 [declares from p.Shape]",
                "test.junit.method:t.ShapeTest#area()", "1 [tests to p.Shape]",
                IMPL2, "1 [calls to p.Shape]",
                IMPL3, "1 [tests to p.Shape]",
                impl2Area, "2 [declares from q.Impl2]",
                impl3Area, "2 [declares from q.Impl3]")));
    }

    @Test
    void callsAndTestsStayIncomingAndDeclaresDoesNot() {
        // p.Shape#area() is declared by p.Shape: an incoming `declares` is not walked under either policy.
        assertThat(walk(DECLARED, RelatedIntent.MODIFY, SHAPE_AREA))
                .containsExactlyEntriesOf(Map.of(SHAPE_AREA, "0 []"))
                .containsExactlyEntriesOf(walk(NONE, RelatedIntent.MODIFY, SHAPE_AREA));
        assertThat(walk(DECLARED, RelatedIntent.MODIFY, SHAPE))
                .containsEntry("test.junit.method:t.ShapeTest#area()", "1 [tests to p.Shape]");
        assertThat(walk(DECLARED, RelatedIntent.MODIFY, MODE)).containsEntry(CLIENT_GO,
                "1 [calls to p.Mode, calls to p.Mode#values()]");
    }

    @Test
    void aDeclaredLinkIsFollowedFromTheSeedsOnlyWhileABaselineLinkReachesHopTwo() {
        // r.Client#go() calls p.Mode, whose dependents q.Infer and q.Blank are one declared hop further: not
        // admitted. q.Holder arrives at hop 2 through `calls`, a baseline incoming link, exactly as on master.
        Map<String, String> expected = new TreeMap<>(Map.of(
                CLIENT_GO, "0 []",
                MODE, "1 [calls from r.Client#go()]",
                "java.method:p.Mode#values()", "1 [calls from r.Client#go(), declares from p.Mode]",
                "java.class:q.Holder", "2 [calls to p.Mode#values()]"));
        assertThat(walk(DECLARED, RelatedIntent.MODIFY, CLIENT_GO)).containsExactlyEntriesOf(expected);
        assertThat(walk(NONE, RelatedIntent.MODIFY, CLIENT_GO)).containsExactlyEntriesOf(expected);
    }

    @Test
    void theMethodSeededPacketIsByteIdentical() {
        for (String seed : List.of(CLIENT_GO, SHAPE_AREA, "java.method:p.Mode#values()")) {
            assertThat(ResponseJson.toJson(modify(DECLARED, seed))).as(seed)
                    .isEqualTo(ResponseJson.toJson(modify(NONE, seed)));
        }
    }

    @Test
    void thePerKindCapAdmitsTheFirstEightImplementorsInVisitOrderSilently() {
        Map<String, String> expected = new TreeMap<>(Map.of(WIDE, "0 []"));
        for (String id : Packet501Fixture.wideImplementors().subList(0, 8)) {
            expected.put(id, "1 [implements to p.Wide]");
        }
        assertThat(walk(DECLARED, RelatedIntent.MODIFY, WIDE)).containsExactlyEntriesOf(expected);

        RelatedContextResponse declared = modify(DECLARED, WIDE);
        assertThat(declared.completeness()).isEqualTo(modify(NONE, WIDE).completeness()).isNull();
        assertThat(declared.rankedResources()).extracting(RankedResource::artifactId)
                .containsExactlyElementsOf(new ArrayList<>(List.of(WIDE)) {{
                    addAll(Packet501Fixture.wideImplementors().subList(0, 8));
                }});
    }

    @Test
    void eachAdmittedDependentIsServedWithItsReasonAndOnePathToTheSeed() {
        RelatedContextResponse mode = modify(DECLARED, MODE);
        assertThat(served(mode)).containsExactly(
                "java.enum:p.Mode [Discovered seed matching the prompt., Matches prompt tokens: mode]",
                "java.method:p.Mode#values() [Matches prompt tokens: mode, declares from p.Mode, calls from r.Client#go()]",
                "java.method:r.Client#go() [calls to p.Mode, calls to p.Mode#values()]",
                "java.class:q.Holder [references_type to p.Mode, calls to p.Mode#values()]",
                "java.class:q.Blank [references_type to p.Mode]",
                "java.class:q.Infer [references_type to p.Mode]");
        assertThat(paths(mode)).containsExactly(
                "java.enum:p.Mode -declares-> java.method:p.Mode#values() [src/p.java:10]",
                "java.method:r.Client#go() -calls-> java.enum:p.Mode [src/r.java:14]",
                "java.method:r.Client#go() -calls-> java.method:p.Mode#values() [src/r.java:15]",
                "java.class:q.Holder -calls-> java.method:p.Mode#values() [src/q.java:16]",
                "java.class:q.Holder -references_type-> java.enum:p.Mode [src/q.java:5]",
                "java.class:q.Blank -references_type-> java.enum:p.Mode [src/q.java:8]",
                "java.class:q.Infer -references_type-> java.enum:p.Mode [src/q.java:6]");

        // q.Impl2 references q.Impl1, and both are served non-seed classes: that link is no new path.
        RelatedContextResponse shape = modify(DECLARED, SHAPE);
        assertThat(paths(shape)).containsExactly(
                "java.interface:p.Shape -declares-> java.method:p.Shape#area() [src/p.java:3]",
                "test.junit.method:t.ShapeTest#area() -tests-> java.interface:p.Shape [src/t.java:9]",
                "java.class:q.Impl1 -implements-> java.interface:p.Shape [src/q.java:1]",
                "java.class:q.Impl2 -implements-> java.interface:p.Shape [src/q.java:1]",
                "java.class:q.Impl3 -implements-> java.interface:p.Shape [src/q.java:1]");
        assertThat(paths(modify(DECLARED, BASE))).containsExactly(
                "java.class:q.Sub -extends-> java.class:p.Base [src/q.java:1]");
    }

    @Test
    void aPromptDerivedTypeSeedAdmitsItsDependents() {
        RelatedContextAssembler.SearchPort search = (query, max, kinds) -> RelatedContextAssembler.SeedSearchHits
                .passThrough(List.of(new RankedResult(MODE, MODE, MatchPhase.BM25, 1, 1.0, List.of("name"), "fixture")));
        RelatedContextRequest request = RelatedContextRequest.builder("safely change Mode")
                .intent(RelatedIntent.MODIFY).maxResponseSize(32768).build();
        RelatedContextResponse response = new RelatedContextAssembler(search, Packet501Fixture.snapshot(), null,
                DECLARED, "g", "index:g:g", "FRESH", Packet501Fixture.edgeTypes()).assemble(request);

        assertThat(response.rankedResources()).extracting(RankedResource::artifactId).contains(MODE,
                "java.class:q.Holder", "java.class:q.Infer", "java.class:q.Blank")
                .doesNotContain("java.class:q.Unused", "java.class:p.ModeHelper", "java.class:r.UsesHolder");
        assertThat(response.rankedResources()).filteredOn(r -> r.artifactId().equals("java.class:q.Infer"))
                .singleElement().extracting(RankedResource::whyRelated)
                .isEqualTo(List.of("references_type to p.Mode"));
    }

    @Test
    void aSnapshotWithoutTheDeclaredLinksServesMastersPackets() {
        Set<String> declared = Set.of("references_type", "extends", "implements");
        List<Link> links = Packet501Fixture.links().stream().filter(l -> !declared.contains(l.type())).toList();
        GraphSnapshot without = Packet501Fixture.snapshot(Packet501Fixture.artifacts(), links);
        for (String seed : List.of(SHAPE, BASE, MODE, WIDE, IMPL1)) {
            for (RelatedIntent intent : RelatedIntent.values()) {
                RelatedContextRequest request = Packet501Fixture.request(intent, seed, 32768);
                assertThat(ResponseJson.toJson(Packet501Fixture.assemble(without, DECLARED, request)))
                        .as(seed + " " + intent)
                        .isEqualTo(ResponseJson.toJson(Packet501Fixture.assemble(without, NONE, request)));
            }
        }
    }
}
