package io.effective.retrieval.core.runtime.context;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.nio.charset.StandardCharsets;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class RelatedContextExpansionRegressionTest {
    private static final String SEED = "java.method:seed";
    private static final String SECOND = "java.method:seed2";
    private static final String A = "java.method:a";
    private static final String B = "java.method:b";
    private static final String C = "java.method:c";
    private static final String CALLER = "java.method:caller";
    private static final String TEST = "test.junit.method:unitTest";
    private static final String DISALLOWED = "java.method:unrelated";

    @Test
    void auditModifyGraphReturnsOriginalIncomingAndOutgoingFacts() {
        GraphSnapshot snapshot = snapshot(auditArtifacts(), auditLinks());
        var result = assemble(snapshot, request(RelatedIntent.MODIFY, List.of(SEED), 60, 15));

        assertThat(ids(result)).containsExactlyInAnyOrder(SEED, A, B, CALLER, TEST);
        assertThat(hops(result)).containsExactlyInAnyOrder(
                SEED + " calls " + A, SEED + " calls " + B,
                CALLER + " calls " + SEED, TEST + " tests " + SEED);
        var incoming = result.relationshipPaths().stream()
                .filter(p -> p.sourceId().equals(TEST)).findFirst().orElseThrow();
        assertThat(result.rankedResources().getFirst().rankEvidence()).extracting(RankFeature::feature)
                .doesNotContain("pathStrength");
        assertThat(incoming.targetId()).isEqualTo(SEED);
        assertThat(incoming.reason()).isEqualTo("fixture " + TEST + " -> " + SEED);
        assertThat(incoming.confidenceMix()).isEqualTo(Map.of("EXACT", 1, "INFERRED", 0, "HEURISTIC", 0, "MANUAL", 0));
        PathHop hop = incoming.path().getFirst();
        assertThat(hop.confidence()).isEqualTo("EXACT");
        assertThat(hop.evidenceRefs()).hasSize(1);
        assertThat(result.evidencePacket()).filteredOn(e -> hop.evidenceRefs().contains(e.id()))
                .singleElement().satisfies(e -> {
                    assertThat(e.artifactId()).isEqualTo(TEST);
                    assertThat(e.sourcePath()).isEqualTo("src/Edges.java");
                    assertThat(e.lineStart()).isEqualTo(4);
                    assertThat(e.reason()).isEqualTo(auditLinks().get(3).evidence().getFirst().reason());
                });
    }

    @Test
    void understandKeepsOutgoingDiscovery() {
        var result = assemble(snapshot(auditArtifacts(), auditLinks()),
                request(RelatedIntent.UNDERSTAND, List.of(SEED), 60, 15));

        assertThat(ids(result)).containsExactlyInAnyOrder(SEED, A, B);
        assertThat(hops(result)).containsExactly(SEED + " calls " + A, SEED + " calls " + B);
    }

    @Test
    void auditGrandchildrenDoNotDisplaceDirectNeighborsAcrossSeeds() {
        var artifacts = new ArrayList<>(auditArtifacts());
        var links = new ArrayList<>(auditLinks());
        artifacts.add(artifact(SECOND));
        artifacts.add(artifact(C));
        links.add(link(SECOND, C, "calls", 6));
        List<String> children = new ArrayList<>();
        for (int i = 0; i < 11; i++) {
            String id = "java.method:child" + i;
            children.add(id);
            artifacts.add(artifact(id));
            links.add(link(A, id, "calls", 10 + i));
        }
        var expected = new ArrayList<>(List.of(SEED, SECOND, A, B, C, CALLER, TEST));
        expected.addAll(children.stream().sorted().limit(8).toList());
        var request = request(RelatedIntent.MODIFY, List.of(SEED, SECOND), 60, 15);

        var forward = assemble(snapshot(artifacts, links), request);
        Collections.reverse(links);
        var reversed = assemble(snapshot(artifacts, links), request);

        assertThat(ids(forward)).containsExactlyInAnyOrderElementsOf(expected);
        assertThat(forward).isEqualTo(reversed);
    }

    @Test
    void directQuotaUsesCanonicalOriginOrderRegardlessOfSeedInputOrder() {
        var artifacts = new ArrayList<>(List.of(artifact(SEED), artifact(SECOND)));
        var links = new ArrayList<Link>();
        var expected = new ArrayList<>(List.of(SEED, SECOND));
        for (String origin : List.of(SEED, SECOND)) {
            for (int i = 0; i < 8; i++) {
                String target = origin + "-direct" + i;
                artifacts.add(artifact(target));
                links.add(link(origin, target, "calls", i + 1));
                if (origin.equals(SEED) || i < 4) {
                    expected.add(target);
                }
            }
        }
        var graph = snapshot(artifacts, links);

        var result = assemble(graph, request(RelatedIntent.UNDERSTAND, List.of(SECOND, SEED), 60, 15));
        var reordered = assemble(graph, request(RelatedIntent.UNDERSTAND, List.of(SEED, SECOND), 60, 15));

        assertThat(ids(result)).containsExactlyInAnyOrderElementsOf(expected);
        assertThat(ids(result)).containsExactlyElementsOf(ids(reordered));
        assertThat(hops(result)).containsExactlyElementsOf(hops(reordered));
    }

    @Test
    void linkAndByteCutsAreReportedTogetherWhenPackingDropsAPath() {
        String wideA = A + "x".repeat(500);
        String wideB = B + "x".repeat(500);
        String wideC = C + "x".repeat(500);
        var artifacts = List.of(SEED, wideA, wideB, wideC).stream()
                .map(RelatedContextExpansionRegressionTest::artifact).toList();
        var graph = snapshot(artifacts, List.of(link(SEED, wideA, "calls", 1),
                link(SEED, wideB, "calls", 2), link(SEED, wideC, "calls", 3)));
        var result = assemble(graph, RelatedContextRequest.builder("understand seed")
                .seedArtifactIds(List.of(SEED)).maxLinks(2).maxResponseSize(6200).build());

        assertThat(bytes(result)).isLessThanOrEqualTo(6200);
        assertThat(ids(result)).containsExactly(SEED, wideA);
        assertThat(hops(result)).containsExactly(SEED + " calls " + wideA);
        assertThat(result.omitted().paths()).isEqualTo(1);
        assertThat(result.omitted().links()).isEqualTo(1);
        assertThat(result.completeness()).containsEntry("state", "truncated");
        assertThat(result.completeness().get("bounds")).asList().extracting(bound ->
                (String) ((Map<?, ?>) bound).get("name")).containsExactly("maxLinks", "maxResponseSize");
    }

    @Test
    void repeatedRoutesAndCyclesExpandAnAdmittedNodeOnlyOnce() {
        var graph = snapshot(List.of(SEED, SECOND, A, B).stream().map(RelatedContextExpansionRegressionTest::artifact).toList(),
                List.of(link(SEED, A, "calls", 1), link(SECOND, A, "calls", 2),
                        link(A, B, "calls", 3), link(A, SEED, "calls", 4)));
        var counts = new AdjacencyCounts(graph);
        var result = assemble(counts.snapshot, request(RelatedIntent.MODIFY, List.of(SEED, SECOND), 60, 0));

        assertThat(ids(result)).containsExactlyInAnyOrder(SEED, SECOND, A, B);
        assertThat(counts.opens).isEqualTo(Map.of("linksFrom:" + SEED, 1, "linksTo:" + SEED, 1,
                "linksFrom:" + SECOND, 1, "linksTo:" + SECOND, 1, "linksFrom:" + A, 1, "linksTo:" + A, 1));
        assertThat(result.rankedResources()).filteredOn(r -> r.artifactId().equals(A)).singleElement()
                .satisfies(r -> assertThat(r.whyRelated()).doesNotHaveDuplicates());
        assertThat(result.relationshipPaths()).isEmpty();
    }

    @Test
    void zeroLinksKeepsExpandedResourcesButSuppressesAllPaths() {
        var graph = snapshot(auditArtifacts(), auditLinks());
        var full = assemble(graph, request(RelatedIntent.UNDERSTAND, List.of(SEED), 60, 15));
        var zero = assemble(graph, request(RelatedIntent.UNDERSTAND, List.of(SEED), 0, 15));

        assertThat(hops(full)).containsExactly(SEED + " calls " + A, SEED + " calls " + B);
        assertThat(ids(zero)).containsExactlyElementsOf(ids(full));
        assertThat(zero.relationshipPaths()).isEmpty();
        assertThat(zero.completeness()).isNull();
    }

    @Test
    void positiveLinkAndPathLimitsHaveIndependentExactFitSemantics() {
        var graph = snapshot(auditArtifacts(), auditLinks());
        var oneLink = assemble(graph, request(RelatedIntent.UNDERSTAND, List.of(SEED), 1, 15));
        var exact = assemble(graph, request(RelatedIntent.UNDERSTAND, List.of(SEED), 2, 15));
        var onePath = assemble(graph, request(RelatedIntent.UNDERSTAND, List.of(SEED), 60, 1));

        assertThat(hops(oneLink)).containsExactly(SEED + " calls " + A);
        assertThat(oneLink.completeness()).isEqualTo(Map.of("state", "truncated",
                "bounds", List.of(Map.of("name", "maxLinks", "limit", 1, "relaxable", true))));
        assertThat(hops(exact)).containsExactly(SEED + " calls " + A, SEED + " calls " + B);
        assertThat(exact.completeness()).isNull();
        assertThat(hops(onePath)).containsExactly(SEED + " calls " + A);
        assertThat(onePath.completeness()).isNull();
    }

    @Test
    void rejectedFanoutIsBoundedWithoutStarvingAnotherSeedOrThePathPhase() {
        var graph = largeGraph(3601, true);
        var counts = new AdjacencyCounts(graph);
        var result = assemble(counts.snapshot, request(RelatedIntent.UNDERSTAND, List.of(SEED, SECOND), 60, 15));

        assertThat(counts.reads.get()).isEqualTo(4800);
        assertThat(ids(result)).containsExactlyInAnyOrder(SEED, SECOND, B);
        assertThat(hops(result)).containsExactly(SECOND + " calls " + B);
        assertThat(result.completeness()).containsEntry("state", "truncated");
        assertThat(result.completeness().get("bounds")).asList().singleElement().satisfies(bound ->
                assertThat((Map<?, ?>) bound).isEqualTo(scanBound()));
    }

    @Test
    void exactlyExhaustingExpansionDoesNotClaimAWorkCutoff() {
        var counts = new AdjacencyCounts(largeGraph(3600, false));
        var result = assemble(counts.snapshot, request(RelatedIntent.UNDERSTAND, List.of(SEED), 60, 0));

        assertThat(counts.reads.get()).isEqualTo(3600);
        assertThat(ids(result)).containsExactly(SEED);
        assertThat(result.completeness()).isNull();
    }

    @Test
    void exactFirstLayerStillChecksWhetherAdmittedNodesHaveUnscannedAdjacency() {
        var initial = largeGraph(3599, false);
        var artifacts = new ArrayList<Artifact>();
        initial.artifacts().forEach(artifacts::add);
        artifacts.add(artifact(A));
        artifacts.add(artifact(B));
        var links = new ArrayList<Link>();
        initial.linksFrom(SEED).forEach(links::add);
        links.add(link(SEED, A, "calls", 1));
        links.add(link(A, B, "calls", 2));
        var counts = new AdjacencyCounts(snapshot(artifacts, links));

        var result = assemble(counts.snapshot, request(RelatedIntent.UNDERSTAND, List.of(SEED), 60, 0));

        assertThat(counts.reads.get()).isEqualTo(3600);
        assertThat(ids(result)).containsExactly(SEED, A);
        assertThat(result.completeness().get("bounds")).asList().containsExactly(scanBound());
    }

    @Test
    void pathAllocationStopsAtItsOwnLimitAndChecksForAnExtraEntry() {
        for (int entries : List.of(1200, 1201)) {
            var counts = new AdjacencyCounts(largeGraph(entries, false));
            var result = assemble(counts.snapshot, request(RelatedIntent.UNDERSTAND, List.of(SEED), 60, 15));

            assertThat(counts.reads.get()).isEqualTo(entries + 1200);
            assertThat(ids(result)).containsExactly(SEED);
            assertThat(result.relationshipPaths()).isEmpty();
            if (entries == 1200) {
                assertThat(result.completeness()).isNull();
            } else {
                assertThat(result.completeness()).containsEntry("state", "truncated");
                assertThat(result.completeness().get("bounds")).asList().singleElement().satisfies(bound ->
                        assertThat((Map<?, ?>) bound).isEqualTo(scanBound()));
            }
        }
    }

    private static Map<String, Object> scanBound() {
        Map<String, Object> expected = new LinkedHashMap<>();
        expected.put("name", "relatedEdgeScanBudget");
        expected.put("limit", null);
        expected.put("relaxable", false);
        return expected;
    }

    @Test
    void hintOnlyCutDisclosesTheByteBoundWithoutClaimingMissingRows() {
        String seed = SEED + "x".repeat(650);
        var graph = snapshot(List.of(artifact(seed)), List.of());
        var complete = assemble(graph, RelatedContextRequest.builder("modify seed")
                .seedArtifactIds(List.of(seed)).maxResponseSize(131072).build());
        var noHints = assemble(graph, RelatedContextRequest.builder("modify seed")
                .seedArtifactIds(List.of(seed)).followUpHintLimit(0).maxResponseSize(131072).build());
        int budget = Math.max(4096, bytes(noHints) + 150);
        assertThat(bytes(complete)).isGreaterThan(budget);
        assertThat(complete.followUpHints()).extracting(FollowUpHint::tool)
                .containsExactly("validate_refactoring", "recommend_tests", "assemble_fix_context", "impact");

        var packed = assemble(graph, RelatedContextRequest.builder("modify seed")
                .seedArtifactIds(List.of(seed)).maxResponseSize(budget).build());

        assertThat(bytes(packed)).isLessThanOrEqualTo(budget);
        assertThat(packed.rankedResources()).containsExactlyElementsOf(complete.rankedResources());
        assertThat(packed.relationshipPaths()).isEmpty();
        assertThat(packed.followUpHints()).isEmpty();
        assertThat(packed.omitted().isEmpty()).isTrue();
        assertThat(packed.omitted().nextSteps()).isEmpty();
        assertThat(packed.completeness()).containsEntry("state", "truncated");
        assertThat(ResponseJson.toJson(packed.completeness())).contains("\"name\":\"maxResponseSize\"");
    }

    @Test
    void roundRobinAlsoReservesInspectionForTheIncomingDirectionOfAHub() {
        var initial = largeGraph(3601, false);
        var artifacts = new ArrayList<Artifact>();
        initial.artifacts().forEach(artifacts::add);
        artifacts.add(artifact(CALLER));
        artifacts.add(artifact(TEST));
        var links = new ArrayList<Link>();
        initial.linksFrom(SEED).forEach(links::add);
        links.add(link(CALLER, SEED, "calls", 3));
        links.add(link(TEST, SEED, "tests", 4));
        var counts = new AdjacencyCounts(snapshot(artifacts, links));

        var result = assemble(counts.snapshot, request(RelatedIntent.MODIFY, List.of(SEED), 60, 15));

        assertThat(counts.reads.get()).isEqualTo(4800);
        assertThat(ids(result)).containsExactlyInAnyOrder(SEED, CALLER, TEST);
        assertThat(hops(result)).containsExactlyInAnyOrder(CALLER + " calls " + SEED, TEST + " tests " + SEED);
        assertThat(result.completeness()).containsEntry("state", "truncated");
        assertThat(result.completeness().get("bounds")).asList().containsExactly(scanBound());
        assertThat(result.omitted().isEmpty()).isTrue();
    }

    @Test
    void kindFiltersKeepExplicitSeedsAndOnlyPathsBetweenRetainedResources() {
        var graph = snapshot(auditArtifacts(), auditLinks());
        var request = RelatedContextRequest.builder("modify seed").seedArtifactIds(List.of(SEED))
                .allowedKinds(List.of("test.junit.method")).excludedKinds(List.of("java.method")).build();

        var result = assemble(graph, request);

        assertThat(ids(result)).containsExactly(SEED, TEST);
        assertThat(hops(result)).containsExactly(TEST + " tests " + SEED);
        var path = result.relationshipPaths().getFirst();
        assertThat(result.evidencePacket()).extracting(EvidenceRecord::id)
                .containsAll(path.path().getFirst().evidenceRefs());
        assertThat(result.summary().deterministic()).startsWith("Intent modify: 2 related resources, 1 relationship path,");
        assertThat(result.completeness()).isNull();
    }

    @Test
    void zeroOutputCapsSkipPathReadsButStillExpandTheSameResources() {
        var graph = snapshot(auditArtifacts(), auditLinks());
        var linkCounts = new AdjacencyCounts(graph);
        var pathCounts = new AdjacencyCounts(graph);
        var defaultCounts = new AdjacencyCounts(graph);
        var noLinks = assemble(linkCounts.snapshot, request(RelatedIntent.UNDERSTAND, List.of(SEED), 0, 15));
        var noPaths = assemble(pathCounts.snapshot, request(RelatedIntent.UNDERSTAND, List.of(SEED), 60, 0));
        var withPaths = assemble(defaultCounts.snapshot, request(RelatedIntent.UNDERSTAND, List.of(SEED), 60, 15));

        assertThat(linkCounts.reads.get()).isEqualTo(2);
        assertThat(pathCounts.reads.get()).isEqualTo(2);
        assertThat(defaultCounts.reads.get()).isEqualTo(4);
        assertThat(noLinks).isEqualTo(noPaths);
        assertThat(ids(noLinks)).containsExactlyElementsOf(ids(withPaths));
        assertThat(hops(withPaths)).containsExactly(SEED + " calls " + A, SEED + " calls " + B);
    }

    @Test
    void pathCountTakesPrecedenceWhenBothOutputLimitsTie() {
        var graph = snapshot(auditArtifacts(), auditLinks());

        var result = assemble(graph, request(RelatedIntent.UNDERSTAND, List.of(SEED), 1, 1));

        assertThat(ids(result)).containsExactlyInAnyOrder(SEED, A, B);
        assertThat(hops(result)).containsExactly(SEED + " calls " + A);
        assertThat(result.completeness()).isNull();
        assertThat(result.followUpHints()).extracting(FollowUpHint::tool).contains("traverse");
    }

    private static int bytes(RelatedContextResponse packet) {
        return ResponseJson.toJson(packet).getBytes(StandardCharsets.UTF_8).length;
    }

    private static GraphSnapshot largeGraph(int rejected, boolean secondSeed) {
        var artifacts = new ArrayList<>(List.of(artifact(SEED)));
        var links = new ArrayList<Link>();
        if (secondSeed) {
            artifacts.add(artifact(SECOND));
            artifacts.add(artifact(B));
            links.add(link(SECOND, B, "calls", 1));
        }
        for (int i = 0; i < rejected; i++) {
            String id = "java.method:rejected" + i;
            artifacts.add(artifact(id));
            links.add(link(SEED, id, "declares_dependency", 2));
        }
        return snapshot(artifacts, links);
    }

    private static List<Artifact> auditArtifacts() {
        return List.of(SEED, A, B, CALLER, TEST, DISALLOWED).stream()
                .map(RelatedContextExpansionRegressionTest::artifact).toList();
    }

    private static List<Link> auditLinks() {
        return List.of(link(SEED, A, "calls", 1), link(SEED, B, "calls", 2),
                link(CALLER, SEED, "calls", 3), link(TEST, SEED, "tests", 4),
                link(DISALLOWED, SEED, "reads", 5));
    }

    private static Artifact artifact(String id) {
        return new Artifact(id, id.substring(0, id.indexOf(':')), "root", id, id, "summary", "",
                "src/Nodes.java", Map.of(), "fixture", "g",
                List.of(new Evidence("fixture", "src/Nodes.java", 1, 1, "fixture artifact",
                        "fixture", Confidence.EXACT)));
    }

    private static Link link(String source, String target, String type, int line) {
        return new Link(source + ":" + type + ":" + target, source, target, type, Confidence.EXACT,
                "fixture " + source + " -> " + target, Map.of(), "fixture", "g",
                List.of(new Evidence("fixture", "src/Edges.java", line, line, "fixture edge",
                        "fixture", Confidence.EXACT)));
    }

    private static GraphSnapshot snapshot(List<Artifact> artifacts, List<Link> links) {
        return new GraphSnapshotStore().build("g", "g", artifacts, links);
    }

    private static RelatedContextRequest request(RelatedIntent intent, List<String> seeds, int links, int paths) {
        return RelatedContextRequest.builder("change seed").intent(intent).seedArtifactIds(seeds)
                .maxLinks(links).maxRelationshipPaths(paths).maxResponseSize(131072).build();
    }

    private static RelatedContextResponse assemble(GraphSnapshot snapshot, RelatedContextRequest request) {
        return new RelatedContextAssembler(null, snapshot, null, new RelatedExpansionPolicy(),
                "g", "index:g:g", "FRESH").assemble(request);
    }

    private static List<String> ids(RelatedContextResponse result) {
        return result.rankedResources().stream().map(RankedResource::artifactId).toList();
    }

    private static List<String> hops(RelatedContextResponse result) {
        return result.relationshipPaths().stream().flatMap(p -> p.path().stream())
                .map(h -> h.sourceId() + " " + h.linkType() + " " + h.targetId()).toList();
    }

    private static final class AdjacencyCounts {
        final GraphSnapshot snapshot;
        final AtomicInteger reads = new AtomicInteger();
        final Map<String, Integer> opens = new LinkedHashMap<>();

        AdjacencyCounts(GraphSnapshot delegate) {
            snapshot = (GraphSnapshot) Proxy.newProxyInstance(GraphSnapshot.class.getClassLoader(),
                    new Class<?>[]{GraphSnapshot.class}, (proxy, method, args) -> {
                        Object value = method.invoke(delegate, args);
                        if (!List.of("linksFrom", "linksTo").contains(method.getName())) {
                            return value;
                        }
                        opens.merge(method.getName() + ":" + args[0], 1, Integer::sum);
                        Iterable<?> links = (Iterable<?>) value;
                        return (Iterable<Object>) () -> new Iterator<>() {
                            private final Iterator<?> iterator = links.iterator();

                            @Override
                            public boolean hasNext() {
                                return iterator.hasNext();
                            }

                            @Override
                            public Object next() {
                                reads.incrementAndGet();
                                return iterator.next();
                            }
                        };
                    });
        }
    }
}
