package io.effective.retrieval.core.runtime.service.search;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.GraphSnapshotSchemaVersions;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 293 (T009–T020): exact-assertion fixture suite for the inheritance-hop appendix delta over
 * feature 280's {@link GraphExpansionReranker}.
 */
class GraphExpansionImplExpandTest {
    private final GraphTraversalService traversal = new GraphTraversalService();
    private final GraphExpansionReranker reranker = new GraphExpansionReranker(traversal);
    private static final RetrievalControls IMPL_ON = RetrievalControls.defaults()
            .withImplExpand(true).withGraphExpand(false);
    private static final RetrievalControls GRAPH_ON = RetrievalControls.defaults().withGraphExpand(true);
    private static final RetrievalControls BOTH_ON = RetrievalControls.defaults()
            .withGraphExpand(true).withImplExpand(true);

    // ─── T009: reverse-implements ──

    @Test
    void reverseImplementsAppendsConcreteClassWithExactProvenance() {
        GraphSnapshot snapshot = snapshot(
                link("java.class:C", "java.interface:I", "implements", Confidence.EXACT));

        List<RankedResult> appendix = expand(seeds(seed("java.interface:I", 0.9)), snapshot, IMPL_ON);

        assertThat(appendix).extracting(RankedResult::artifactId).containsExactly("java.class:C");
        assertThat(appendix.get(0).matchPhase()).isEqualTo(MatchPhase.GRAPH);
        assertThat(appendix.get(0).score()).isEqualTo(0.9);
        assertThat(appendix.get(0).explanation())
                .isEqualTo("graph-expanded from java.interface:I via implements (EXACT)");
    }

    // ─── T010: reverse-overrides ──

    @Test
    void reverseOverridesAppendsConcreteMethodWithExactProvenance() {
        GraphSnapshot snapshot = snapshot(
                link("java.method:C#m", "java.method:I#m", "overrides", Confidence.EXACT));

        List<RankedResult> appendix = expand(seeds(seed("java.method:I#m", 0.85)), snapshot, IMPL_ON);

        assertThat(appendix).extracting(RankedResult::artifactId).containsExactly("java.method:C#m");
        assertThat(appendix.get(0).explanation())
                .isEqualTo("graph-expanded from java.method:I#m via overrides (EXACT)");
    }

    // ─── T011: reverse-extends direct subtype only ──

    @Test
    void reverseExtendsAppendsDirectSubtypeNotGrandchild() {
        GraphSnapshot snapshot = snapshot(
                link("java.class:Concrete", "java.class:AbstractBase", "extends", Confidence.EXACT),
                link("java.class:Deeper", "java.class:Concrete", "extends", Confidence.EXACT));

        List<RankedResult> appendix = expand(seeds(seed("java.class:AbstractBase", 0.8)), snapshot, IMPL_ON);

        assertThat(appendix).extracting(RankedResult::artifactId).containsExactly("java.class:Concrete");
        assertThat(appendix.get(0).explanation())
                .isEqualTo("graph-expanded from java.class:AbstractBase via extends (EXACT)");
    }

    // ─── T012: FR-011a sub-interface + kind guard with sentinel ──

    @Test
    void reverseExtendsFromInterfaceAppendsSubInterfaceWhenUnscoped() {
        GraphSnapshot snapshot = snapshot(
                link("java.interface:SubI", "java.interface:I", "extends", Confidence.EXACT));

        List<RankedResult> appendix = expand(seeds(seed("java.interface:I", 0.9)), snapshot, IMPL_ON);

        assertThat(appendix).extracting(RankedResult::artifactId).containsExactly("java.interface:SubI");
    }

    @Test
    void kindScopedQueryDropsSubInterfaceButKeepsClassImplementerViaSentinel() {
        GraphSnapshot snapshot = snapshot(
                link("java.interface:SubI", "java.interface:I", "extends", Confidence.EXACT),
                link("java.class:CS", "java.interface:IS", "implements", Confidence.EXACT));

        List<RankedResult> seeds = seeds(seed("java.interface:I", 0.9), seed("java.interface:IS", 0.85));
        List<RankedResult> appendix = reranker.expand(seeds, seeds, Set.of("java.class"), null, snapshot, IMPL_ON);

        assertThat(appendix).extracting(RankedResult::artifactId).containsExactly("java.class:CS");
    }

    // ─── T013: self-selection implements with sentinel ──

    @Test
    void concreteClassWithNoIncomingImplementsAppendsNothingForImplementsButSentinelExpands() {
        GraphSnapshot snapshot = snapshot(
                link("java.class:CS", "java.interface:IS", "implements", Confidence.EXACT));

        List<RankedResult> seeds = seeds(seed("java.class:C", 0.9), seed("java.interface:IS", 0.85));
        List<RankedResult> appendix = expand(seeds, snapshot, IMPL_ON);

        assertThat(appendix).extracting(RankedResult::artifactId).containsExactly("java.class:CS");
        assertThat(appendix).extracting(RankedResult::artifactId).doesNotContain("java.class:C");
    }

    // ─── T014: extends fan-out + guard with sentinel ──

    @Test
    void baseClassWithManySubclassesBoundedToMaxPerSeed() {
        List<Link> links = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            links.add(link("java.class:Sub" + i, "java.class:Base", "extends", Confidence.EXACT));
        }
        GraphSnapshot snapshot = snapshot(links.toArray(new Link[0]));

        List<RankedResult> appendix = expand(seeds(seed("java.class:Base", 1.0)), snapshot, IMPL_ON);

        // Feature 319: all SEVEN subclasses are returned, not the quota's five. Seven rows against a
        // global cap of twenty-five is not a bounded response — it is a withheld one, and the budget
        // fill hands the spare slots back. The inheritance walk is bounded by the CAP, which is what
        // this test now pins; the quota remains the allocation rule when seeds compete.
        assertThat(appendix).hasSize(7);
        assertThat(appendix).extracting(RankedResult::artifactId)
                .containsExactly("java.class:Sub0", "java.class:Sub1", "java.class:Sub2",
                        "java.class:Sub3", "java.class:Sub4", "java.class:Sub5", "java.class:Sub6");
    }

    @Test
    void kindGuardDropsSubclassesButSentinelImplementerPresent() {
        List<Link> links = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            links.add(link("java.interface:Sub" + i, "java.class:Base", "extends", Confidence.EXACT));
        }
        links.add(link("java.class:CS", "java.interface:IS", "implements", Confidence.EXACT));
        GraphSnapshot snapshot = snapshot(links.toArray(new Link[0]));

        List<RankedResult> seeds = seeds(seed("java.class:Base", 0.9), seed("java.interface:IS", 0.85));
        List<RankedResult> appendix = reranker.expand(seeds, seeds, Set.of("java.class"), null, snapshot, IMPL_ON);

        assertThat(appendix).extracting(RankedResult::artifactId).containsExactly("java.class:CS");
    }

    // ─── T015: confidence decay order ──

    @Test
    void exactImplementerOrdersAboveInferredImplementer() {
        GraphSnapshot snapshot = snapshot(
                link("java.class:Exact", "java.interface:I", "implements", Confidence.EXACT),
                link("java.class:Inferred", "java.interface:I", "implements", Confidence.INFERRED));

        List<RankedResult> appendix = expand(seeds(seed("java.interface:I", 1.0)), snapshot, IMPL_ON);

        assertThat(appendix).extracting(RankedResult::artifactId)
                .containsExactly("java.class:Exact", "java.class:Inferred");
        assertThat(appendix).extracting(RankedResult::score).containsExactly(1.0, 0.85);
    }

    // ─── T016: per-seed quota + global cap ──

    @Test
    void hubInterfaceQuotaAndGlobalCapApplyExactMembership() {
        List<Link> links = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            links.add(link("java.class:Impl" + i, "java.interface:Hub", "implements", Confidence.EXACT));
        }
        links.add(link("java.class:OtherImpl", "java.interface:Other", "implements", Confidence.EXACT));
        GraphSnapshot snapshot = snapshot(links.toArray(new Link[0]));

        List<RankedResult> appendix = expand(
                seeds(seed("java.interface:Hub", 1.0), seed("java.interface:Other", 0.9)), snapshot, IMPL_ON);

        List<String> ids = appendix.stream().map(RankedResult::artifactId).toList();
        // Feature 319: the hub's fifth and sixth implementers now arrive too, through the budget fill,
        // strictly after `OtherImpl` has been allocated its slot. The property this test guards — the
        // hub does NOT crowd out the other interface's implementer — is asserted directly below rather
        // than inferred from the quota that used to imply it.
        assertThat(ids).contains("java.class:Impl0", "java.class:Impl4", "java.class:OtherImpl");
        assertThat(ids).contains("java.class:Impl5", "java.class:Impl6");
        assertThat(appendix).isSortedAccordingTo((a, b) -> {
            int byScore = Double.compare(b.score(), a.score());
            return byScore != 0 ? byScore : a.artifactId().compareTo(b.artifactId());
        });
    }

    // ─── T017: dedup with sentinel ──

    @Test
    void implementerAlreadyInLexicalBlockNotReappendedSentinelStillAppended() {
        GraphSnapshot snapshot = snapshot(
                link("java.class:Overlap", "java.interface:I1", "implements", Confidence.EXACT),
                link("java.class:Fresh", "java.interface:I2", "implements", Confidence.EXACT));

        List<RankedResult> seedRows = seeds(
                seed("java.interface:I1", 0.9), seed("java.interface:I2", 0.85));
        List<RankedResult> lexicalRows = seeds(seed("java.class:Overlap", 0.5));

        List<RankedResult> appendix = reranker.expand(seedRows, lexicalRows, Set.of(), null, snapshot, IMPL_ON);

        assertThat(appendix).extracting(RankedResult::artifactId).containsExactly("java.class:Fresh");
    }

    @Test
    void multiSeedTiedScoreKeepsProvenanceFromLowerSeedArtifactId() {
        GraphSnapshot snapshot = snapshot(
                link("java.class:N", "java.interface:Beta", "implements", Confidence.EXACT),
                link("java.class:N", "java.interface:Alpha", "implements", Confidence.EXACT));

        List<RankedResult> appendix = expand(
                seeds(seed("java.interface:Beta", 0.8), seed("java.interface:Alpha", 0.8)), snapshot, IMPL_ON);

        assertThat(appendix).extracting(RankedResult::artifactId).containsExactly("java.class:N");
        assertThat(appendix.get(0).explanation())
                .isEqualTo("graph-expanded from java.interface:Alpha via implements (EXACT)");
    }

    // ─── T018: active-kind/module guard with sentinel ──

    @Test
    void kindExcludedNeighboursDroppedSentinelOfRequestedKindAppended() {
        GraphSnapshot snapshot = snapshot(
                link("java.method:Wrong", "java.interface:Ctrl", "overrides", Confidence.EXACT),
                link("java.class:Right", "java.interface:Sent", "implements", Confidence.EXACT));

        List<RankedResult> seeds = seeds(seed("java.interface:Ctrl", 0.9), seed("java.interface:Sent", 0.85));
        List<RankedResult> appendix = reranker.expand(seeds, seeds, Set.of("java.class"), null, snapshot, IMPL_ON);

        assertThat(appendix).extracting(RankedResult::artifactId).containsExactly("java.class:Right");
    }

    @Test
    void moduleFilterDropsOutOfModuleNeighbourSentinelInModuleAppended() {
        Artifact inModule = artifactWithModule("java.class:InMod", "mod-a");
        Artifact outModule = artifactWithModule("java.class:OutMod", "mod-b");
        Artifact seedArt = artifactWithModule("java.interface:I", "mod-a");
        GraphSnapshot snapshot = snapshotWith(
                List.of(inModule, outModule, seedArt),
                List.of(link("java.class:InMod", "java.interface:I", "implements", Confidence.EXACT),
                        link("java.class:OutMod", "java.interface:I", "implements", Confidence.EXACT)));

        List<RankedResult> appendix = reranker.expand(
                seeds(seed("java.interface:I", 0.9)), seeds(seed("java.interface:I", 0.9)),
                Set.of(), "mod-a", snapshot, IMPL_ON);

        assertThat(appendix).extracting(RankedResult::artifactId).containsExactly("java.class:InMod");
    }

    @Test
    void emptyKindsNullModulePassesAllKinds() {
        GraphSnapshot snapshot = snapshot(
                link("java.class:C", "java.interface:I", "implements", Confidence.EXACT));

        List<RankedResult> appendix = reranker.expand(
                seeds(seed("java.interface:I", 0.9)), seeds(seed("java.interface:I", 0.9)),
                Set.of(), null, snapshot, IMPL_ON);

        assertThat(appendix).extracting(RankedResult::artifactId).containsExactly("java.class:C");
    }

    // ─── T019: evidence resolution ──

    @Test
    void resolvableLocationYieldsEvidenceAvailableTrue() {
        GraphSnapshot snapshot = snapshot(
                link("java.class:C", "java.interface:I", "implements", Confidence.EXACT));

        List<RankedResult> appendix = expand(seeds(seed("java.interface:I", 0.9)), snapshot, IMPL_ON);

        assertThat(appendix.get(0).sourceLocation()).isNotBlank();
        assertThat(appendix.get(0).evidenceAvailable()).isTrue();
    }

    @Test
    void locationlessImplementerKeptWithEvidenceAvailableFalse() {
        Artifact locationless = new Artifact("java.class:C", "java.class", "root", "C", "C",
                "summary", "", "", Map.of(), "test", "generation-1",
                List.of(new Evidence("test", "src/C.java", 1, 1, "C", "fixture", Confidence.EXACT)));
        GraphSnapshot snapshot = snapshotWith(
                List.of(locationless, artifact("java.interface:I")),
                List.of(link("java.class:C", "java.interface:I", "implements", Confidence.EXACT)));

        List<RankedResult> appendix = expand(seeds(seed("java.interface:I", 0.9)), snapshot, IMPL_ON);

        assertThat(appendix).extracting(RankedResult::artifactId).containsExactly("java.class:C");
        assertThat(appendix.get(0).evidenceAvailable()).isFalse();
    }

    // ─── T020: flag independence + determinism ──

    @Test
    void implExpandOnlyExpandsInheritanceEdgesNotCallFamily() {
        GraphSnapshot snapshot = snapshot(
                link("java.class:C", "java.interface:I", "implements", Confidence.EXACT),
                link("java.class:Caller", "java.interface:I", "calls", Confidence.EXACT));

        List<RankedResult> appendix = expand(seeds(seed("java.interface:I", 0.9)), snapshot, IMPL_ON);

        assertThat(appendix).extracting(RankedResult::artifactId).containsExactly("java.class:C");
    }

    @Test
    void graphExpandOnlyProducesCallFamilyAppendixNoInheritanceRows() {
        GraphSnapshot snapshot = snapshot(
                link("java.class:C", "java.interface:I", "implements", Confidence.EXACT),
                link("java.class:Caller", "java.interface:I", "calls", Confidence.EXACT));

        List<RankedResult> appendix = expand(seeds(seed("java.interface:I", 0.9)), snapshot, GRAPH_ON);

        assertThat(appendix).extracting(RankedResult::artifactId).containsExactly("java.class:Caller");
    }

    @Test
    void bothFlagsOnExpandsUnionIntoSharedBoundedAppendix() {
        GraphSnapshot snapshot = snapshot(
                link("java.class:C", "java.interface:I", "implements", Confidence.EXACT),
                link("java.class:Caller", "java.interface:I", "calls", Confidence.EXACT));

        List<RankedResult> appendix = expand(seeds(seed("java.interface:I", 0.9)), snapshot, BOTH_ON);

        assertThat(appendix).extracting(RankedResult::artifactId)
                .containsExactly("java.class:C", "java.class:Caller");
        assertThat(appendix.size()).isLessThanOrEqualTo(GraphExpansionReranker.MAX_INJECTED);
    }

    @Test
    void danglingReverseImplementerIsDroppedSentinelStillAppended() {
        // FR-014: traversal surfaces a reverse-implements hop whose source id is absent from the snapshot
        // artifact table — dropped with NO GRAPH row. A positive sentinel in the same expand() call proves
        // expansion ran (not a false-green gate skip).
        Artifact iface = artifact("java.interface:I");
        Artifact sentinelIface = artifact("java.interface:IS");
        Artifact sentinelImpl = artifact("java.class:CS");
        Link dangling = link("java.class:Ghost", "java.interface:I", "implements", Confidence.EXACT);
        Link kept = link("java.class:CS", "java.interface:IS", "implements", Confidence.EXACT);
        GraphSnapshot stub = danglingImplementsStub(iface, sentinelIface, sentinelImpl, dangling, kept);

        List<RankedResult> appendix = reranker.expand(
                seeds(seed("java.interface:I", 0.9), seed("java.interface:IS", 0.85)),
                seeds(seed("java.interface:I", 0.9), seed("java.interface:IS", 0.85)),
                Set.of(), null, stub, IMPL_ON);

        assertThat(appendix).extracting(RankedResult::artifactId).containsExactly("java.class:CS");
        assertThat(appendix).extracting(RankedResult::artifactId).doesNotContain("java.class:Ghost");
    }

    @Test
    void globalCapExactOrderWhenUnionExceedsMaxInjected() {
        // TQ-001 (vii): post-quota union > MAX_INJECTED(25) — assert the EXACT top-25 survivor ids AND order.
        List<Link> links = new ArrayList<>();
        List<RankedResult> seeds = new ArrayList<>();
        List<String> expectedTop25 = new ArrayList<>();
        for (int s = 0; s < 6; s++) {
            String seedId = "java.interface:Seed" + s;
            seeds.add(seed(seedId, 0.9 - s * 0.1));
            for (int c = 0; c < GraphExpansionReranker.MAX_PER_SEED; c++) {
                String implId = "java.class:N_" + s + "_" + c;
                links.add(link(implId, seedId, "implements", Confidence.EXACT));
                if (s < 5) {
                    expectedTop25.add(implId);
                }
            }
        }
        GraphSnapshot snapshot = snapshot(links.toArray(new Link[0]));

        List<RankedResult> appendix = expand(seeds, snapshot, IMPL_ON);

        assertThat(appendix).hasSize(GraphExpansionReranker.MAX_INJECTED);
        assertThat(appendix).extracting(RankedResult::artifactId).containsExactly(expectedTop25.toArray(String[]::new));
        assertThat(appendix).isSortedAccordingTo((a, b) -> {
            int byScore = Double.compare(b.score(), a.score());
            return byScore != 0 ? byScore : a.artifactId().compareTo(b.artifactId());
        });
    }

    @Test
    void repeatedExpandIsByteIdentical() {
        GraphSnapshot snapshot = snapshot(
                link("java.class:C", "java.interface:I", "implements", Confidence.EXACT),
                link("java.class:D", "java.interface:I", "implements", Confidence.INFERRED));

        List<RankedResult> seeds = seeds(seed("java.interface:I", 0.9));
        List<RankedResult> first = expand(seeds, snapshot, IMPL_ON);
        List<RankedResult> second = expand(seeds, snapshot, IMPL_ON);

        assertThat(second).isEqualTo(first);
    }

    @Test
    void implExpandOffReturnsEmptyAppendix() {
        GraphSnapshot snapshot = snapshot(
                link("java.class:C", "java.interface:I", "implements", Confidence.EXACT));
        assertThat(expand(seeds(seed("java.interface:I", 0.9)), snapshot, RetrievalControls.defaults()))
                .isEmpty();
    }

    // ─── fixtures ──

    private List<RankedResult> expand(List<RankedResult> rows, GraphSnapshot snapshot,
            RetrievalControls controls) {
        return reranker.expand(rows, rows, Set.of(), null, snapshot, controls);
    }

    private static List<RankedResult> seeds(RankedResult... rows) {
        return List.of(rows);
    }

    private static RankedResult seed(String artifactId, double score) {
        String kind = artifactId.substring(0, artifactId.indexOf(':'));
        return new RankedResult(artifactId, artifactId, artifactId, "", MatchPhase.EXACT, 1, score,
                List.of("id"), "src/Seed.java", true, "seed", Confidence.EXACT, List.of(),
                kind, "root", null, null, null);
    }

    private GraphSnapshot snapshot(Link... links) {
        Map<String, Artifact> artifacts = new LinkedHashMap<>();
        for (Link l : links) {
            artifacts.computeIfAbsent(l.sourceId(), GraphExpansionImplExpandTest::artifact);
            artifacts.computeIfAbsent(l.targetId(), GraphExpansionImplExpandTest::artifact);
        }
        return new GraphSnapshotStore().build("generation-1", "generation-1",
                new ArrayList<>(artifacts.values()), List.of(links));
    }

    private GraphSnapshot snapshotWith(List<Artifact> artifacts, List<Link> links) {
        return new GraphSnapshotStore().build("generation-1", "generation-1", artifacts, links);
    }

    private static Artifact artifact(String id) {
        return artifactWithModule(id, "root");
    }

    private static Artifact artifactWithModule(String id, String module) {
        String kind = id.substring(0, id.indexOf(':'));
        String name = id.substring(id.indexOf(':') + 1);
        return new Artifact(id, kind, module, name, name, "summary", "", "src/" + name + ".java",
                Map.of(), "test", "generation-1",
                List.of(new Evidence("test", "src/" + name + ".java", 1, 1, id, "fixture", Confidence.EXACT)));
    }

    private static Link link(String source, String target, String type, Confidence confidence) {
        Evidence evidence = new Evidence("test", "src/Graph.java", 1, 1, source + " -> " + target,
                "fixture", confidence);
        return new Link(source + "|" + type + "|" + target, source, target, type, confidence, "producer",
                Map.of(), "test", "generation-1", List.of(evidence));
    }

    /**
     * A stub snapshot that exposes a reverse-implements link whose source id is NOT registered in
     * {@link #artifact(String)} — mimicking a post-load dangling reference the reranker must drop (FR-014).
     */
    private static GraphSnapshot danglingImplementsStub(Artifact iface, Artifact sentinelIface,
            Artifact sentinelImpl, Link dangling, Link kept) {
        return new GraphSnapshot() {
            @Override
            public String schemaVersion() {
                return GraphSnapshotSchemaVersions.GRAPH_SNAPSHOT_V1;
            }

            @Override
            public String artifactGenerationId() {
                return "generation-1";
            }

            @Override
            public String graphGenerationId() {
                return "generation-1";
            }

            @Override
            public long artifactCount() {
                return 3;
            }

            @Override
            public long linkCount() {
                return 2;
            }

            @Override
            public Optional<Artifact> artifact(String id) {
                if (iface.id().equals(id)) {
                    return Optional.of(iface);
                }
                if (sentinelIface.id().equals(id)) {
                    return Optional.of(sentinelIface);
                }
                if (sentinelImpl.id().equals(id)) {
                    return Optional.of(sentinelImpl);
                }
                return Optional.empty();
            }

            @Override
            public boolean exists(String id) {
                return artifact(id).isPresent();
            }

            @Override
            public Iterable<Artifact> artifacts() {
                return List.of(iface, sentinelIface, sentinelImpl);
            }

            @Override
            public Iterable<String> neighborsOut(String id) {
                return List.of();
            }

            @Override
            public Iterable<String> neighborsIn(String id) {
                return List.of();
            }

            @Override
            public Iterable<Link> linksFrom(String id) {
                return List.of();
            }

            @Override
            public Iterable<Link> linksTo(String id) {
                if (iface.id().equals(id)) {
                    return List.of(dangling);
                }
                if (sentinelIface.id().equals(id)) {
                    return List.of(kept);
                }
                return List.of();
            }

            @Override
            public Iterable<Link> linksUnboundedScan() {
                return List.of(dangling, kept);
            }
        };
    }
}
