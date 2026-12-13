package io.effective.retrieval.core.runtime.service.search;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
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
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 299 (T007): the {@link GraphExpansionReranker} priority-seed lane. Priority seeds are retained
 * UNCONDITIONALLY ahead of the {@code seedRows.subList(0, MAX_SEEDS)} lexical slice (D1/FR-006a), so a
 * lexically buried subject still drives the reverse walk. Empty priority ⇒ byte-identical to the pre-299
 * appendix (280/293 parity). Load-bearing positive control: TQ-006 (subject provably below MAX_SEEDS).
 */
class GraphExpansionRerankerPrioritySeedTest {
    private final GraphTraversalService traversal = new GraphTraversalService();
    private final GraphExpansionReranker reranker = new GraphExpansionReranker(traversal);
    private static final RetrievalControls ON = RetrievalControls.defaults().withGraphExpand(true);

    // ─── (i) empty prioritySeeds ⇒ byte-identical to the pre-param (6-arg) expand ──

    @Test
    void emptyPrioritySeedsIsByteIdenticalToPreParamExpand() {
        GraphSnapshot snapshot = snapshot(
                link("java.class:Caller", "java.class:S", "calls", Confidence.EXACT),
                link("java.class:Injector", "java.class:S", "injects", Confidence.INFERRED));
        List<RankedResult> rows = List.of(seed("java.class:S", 0.9));

        List<RankedResult> preParam = reranker.expand(rows, rows, Set.of(), null, snapshot, ON);
        List<RankedResult> emptyPriority = reranker.expand(rows, rows, Set.of(), null, snapshot, ON, List.of());
        List<RankedResult> nullPriority = reranker.expand(rows, rows, Set.of(), null, snapshot, ON, null);

        assertThat(emptyPriority).isEqualTo(preParam);
        assertThat(nullPriority).isEqualTo(preParam);
        // No seedSubjectId stamped on any row when there are no priority seeds.
        assertThat(emptyPriority).allMatch(r -> r.seedSubjectId() == null);
    }

    // ─── (ii) TQ-006: a subject buried below MAX_SEEDS still injects its neighbours ──

    @Test
    void subjectBuriedBelowMaxSeedsStillInjectsItsNeighboursViaPriorityLane() {
        // Fill the entire MAX_SEEDS lexical window with junk classes that have NO reverse edges, so the
        // lexical slice contributes nothing. The subject "java.class:Subject" is NOT a lexical seed at all
        // (it would land beyond the window if appended into seedRows — the forbidden truncation); it is
        // supplied ONLY through the priority lane and DOES have a reverse `tests` caller.
        List<RankedResult> lexicalSeeds = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        for (int i = 0; i < GraphExpansionReranker.MAX_SEEDS + 5; i++) {
            lexicalSeeds.add(bm25("java.class:Junk" + String.format("%02d", i), 0.9 - i * 0.01));
        }
        links.add(link("test.junit.method:CoversSubject", "java.class:Subject", "tests", Confidence.EXACT));
        GraphSnapshot snapshot = snapshotWith(
                withArtifacts(lexicalSeeds, links, "java.class:Subject"), links);

        RankedResult subjectSeed = seed("java.class:Subject", 1.0);

        // Positive control: WITHOUT the priority lane the subject never expands (it is not a lexical seed).
        List<RankedResult> withoutPriority =
                reranker.expand(lexicalSeeds, lexicalSeeds, Set.of(), null, snapshot, ON, List.of());
        assertThat(withoutPriority).extracting(RankedResult::artifactId)
                .doesNotContain("test.junit.method:CoversSubject");

        // WITH the priority lane the subject's neighbour is injected and stamped with the subject id.
        List<RankedResult> withPriority = reranker.expand(lexicalSeeds, lexicalSeeds, Set.of(), null,
                snapshot, ON, List.of(subjectSeed));
        assertThat(withPriority).extracting(RankedResult::artifactId)
                .containsExactly("test.junit.method:CoversSubject");
        assertThat(withPriority.get(0).seedSubjectId()).isEqualTo("java.class:Subject");
        assertThat(withPriority.get(0).matchPhase()).isEqualTo(MatchPhase.GRAPH);
    }

    // ─── (iii) bounds still hold with priority seeds ──

    @Test
    void maxPerSeedCapAppliesToAPriorityHubSeed() {
        // A priority hub seed with 7 EXACT callers ⇒ only MAX_PER_SEED(5) lowest-artifactId survivors.
        List<Link> links = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            links.add(link("java.class:H" + i, "java.class:Hub", "calls", Confidence.EXACT));
        }
        GraphSnapshot snapshot = snapshot(links.toArray(new Link[0]));

        List<RankedResult> appendix = reranker.expand(List.of(), List.of(), Set.of(), null, snapshot, ON,
                List.of(seed("java.class:Hub", 1.0)));

        // Feature 319: a lone priority hub seed with seven callers now returns all seven — the quota
        // allocates, and with no other seed competing the budget fill returns the spare capacity. What
        // still bounds a priority seed is the GLOBAL CAP, asserted below and exercised by
        // globalMaxInjectedCapHoldsAcrossManyPrioritySeeds.
        assertThat(appendix).hasSize(7);
        assertThat(appendix).extracting(RankedResult::artifactId)
                .containsExactly("java.class:H0", "java.class:H1", "java.class:H2", "java.class:H3",
                        "java.class:H4", "java.class:H5", "java.class:H6");
        // Every injected row carries the subject provenance.
        assertThat(appendix).allMatch(r -> "java.class:Hub".equals(r.seedSubjectId()));
    }

    @Test
    void globalMaxInjectedCapHoldsAcrossManyPrioritySeeds() {
        List<Link> links = new ArrayList<>();
        List<RankedResult> prioritySeeds = new ArrayList<>();
        // 6 priority seeds × 5 callers = 30 candidates > MAX_INJECTED(25).
        for (int s = 0; s < 6; s++) {
            String seedId = "java.class:P" + s;
            prioritySeeds.add(seed(seedId, 0.9 - s * 0.1));
            for (int c = 0; c < 5; c++) {
                links.add(link("java.class:N_" + s + "_" + c, seedId, "calls", Confidence.EXACT));
            }
        }
        GraphSnapshot snapshot = snapshot(links.toArray(new Link[0]));

        List<RankedResult> appendix = reranker.expand(List.of(), List.of(), Set.of(), null, snapshot, ON,
                prioritySeeds);

        assertThat(appendix).hasSize(GraphExpansionReranker.MAX_INJECTED);
        assertThat(appendix).extracting(RankedResult::artifactId).doesNotHaveDuplicates();
    }

    // ─── (iv) INV-6/O1: injected-row band == hop band (weakest-hop), phase GRAPH, never upgraded ──

    @Test
    void injectedRowBandIsTheHopBandNotUpgradedByTheExactlyResolvedSubject() {
        // The subject seed is resolved EXACT-ly (score 1.0, Confidence.EXACT), but its neighbour is reached
        // via an INFERRED `tests` edge. The injected row MUST carry the INFERRED hop band — the exact
        // subject resolution does NOT upgrade the neighbour to EXACT (RC-002).
        GraphSnapshot snapshot = snapshot(
                link("test.junit.method:Cover", "java.class:Subject", "tests", Confidence.INFERRED));

        List<RankedResult> appendix = reranker.expand(List.of(), List.of(), Set.of(), null, snapshot, ON,
                List.of(seed("java.class:Subject", 1.0)));

        assertThat(appendix).hasSize(1);
        assertThat(appendix.get(0).confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(appendix.get(0).confidence()).isNotEqualTo(Confidence.EXACT);
        assertThat(appendix.get(0).matchPhase()).isEqualTo(MatchPhase.GRAPH);
        assertThat(appendix.get(0).seedSubjectId()).isEqualTo("java.class:Subject");
    }

    @Test
    void prioritySeedAlreadyInLexicalSliceIsNotWalkedTwiceAndStampsProvenance() {
        // The subject is ALSO the (only) lexical seed. It must expand once; the neighbour is stamped with
        // the subject id (priority provenance) and appears exactly once (no double-append).
        GraphSnapshot snapshot = snapshot(
                link("java.class:Caller", "java.class:Subject", "calls", Confidence.EXACT));
        List<RankedResult> rows = List.of(seed("java.class:Subject", 0.9));

        List<RankedResult> appendix = reranker.expand(rows, rows, Set.of(), null, snapshot, ON,
                List.of(seed("java.class:Subject", 1.0)));

        assertThat(appendix).extracting(RankedResult::artifactId).containsExactly("java.class:Caller");
        assertThat(appendix.get(0).seedSubjectId()).isEqualTo("java.class:Subject");
    }

    // ─────────────────────────────────────────── fixtures ──

    private static RankedResult seed(String artifactId, double score) {
        return new RankedResult(artifactId, artifactId, artifactId, "", MatchPhase.EXACT, 1, score,
                List.of("id"), "src/Seed.java", true, "seed", Confidence.EXACT, List.of(),
                "java.class", "root", null, null, null);
    }

    private static RankedResult bm25(String artifactId, double score) {
        return new RankedResult(artifactId, artifactId, artifactId, "", MatchPhase.BM25, 1, score,
                List.of("text"), "src/Bm.java", true, "bm25", Confidence.HEURISTIC, List.of(),
                "java.class", "root", null, null, null);
    }

    private GraphSnapshot snapshot(Link... links) {
        Map<String, Artifact> artifacts = new LinkedHashMap<>();
        for (Link l : links) {
            artifacts.computeIfAbsent(l.sourceId(), GraphExpansionRerankerPrioritySeedTest::artifact);
            artifacts.computeIfAbsent(l.targetId(), GraphExpansionRerankerPrioritySeedTest::artifact);
        }
        return new GraphSnapshotStore().build("generation-1", "generation-1",
                new ArrayList<>(artifacts.values()), List.of(links));
    }

    private GraphSnapshot snapshotWith(List<Artifact> artifacts, List<Link> links) {
        return new GraphSnapshotStore().build("generation-1", "generation-1", artifacts, links);
    }

    /** Materialize artifacts for the junk lexical seeds, every link endpoint, and any extra ids. */
    private static List<Artifact> withArtifacts(List<RankedResult> lexicalSeeds, List<Link> links,
            String... extraIds) {
        Map<String, Artifact> artifacts = new LinkedHashMap<>();
        for (RankedResult row : lexicalSeeds) {
            artifacts.computeIfAbsent(row.artifactId(), GraphExpansionRerankerPrioritySeedTest::artifact);
        }
        for (Link l : links) {
            artifacts.computeIfAbsent(l.sourceId(), GraphExpansionRerankerPrioritySeedTest::artifact);
            artifacts.computeIfAbsent(l.targetId(), GraphExpansionRerankerPrioritySeedTest::artifact);
        }
        for (String id : extraIds) {
            artifacts.computeIfAbsent(id, GraphExpansionRerankerPrioritySeedTest::artifact);
        }
        return new ArrayList<>(artifacts.values());
    }

    private static Artifact artifact(String id) {
        String kind = id.substring(0, id.indexOf(':'));
        String name = id.substring(id.indexOf(':') + 1);
        return new Artifact(id, kind, "root", name, name, "summary", "", "src/" + name + ".java",
                Map.of(), "test", "generation-1",
                List.of(new Evidence("test", "src/" + name + ".java", 1, 1, id, "fixture", Confidence.EXACT)));
    }

    private static Link link(String source, String target, String type, Confidence confidence) {
        Evidence evidence = new Evidence("test", "src/Graph.java", 1, 1, source + " -> " + target,
                "fixture", confidence);
        return new Link(source + "|" + type + "|" + target, source, target, type, confidence, "fixture",
                Map.of(), "test", "generation-1", List.of(evidence));
    }
}
