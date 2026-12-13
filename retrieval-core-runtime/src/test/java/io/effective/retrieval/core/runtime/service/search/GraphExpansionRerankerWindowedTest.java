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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 473 (plan D1): one walk, two selections.
 *
 * <p>{@code control} must be today's appendix exactly, whatever was deferred, because the served path
 * falls back to it whenever nothing is promoted (US3-3). {@code windowed} is the same selection run
 * with the deferred candidates (off-window lexical copies) included.
 */
class GraphExpansionRerankerWindowedTest {
    private final GraphExpansionReranker reranker = new GraphExpansionReranker(new GraphTraversalService());
    private static final RetrievalControls ON = RetrievalControls.defaults().withGraphExpand(true);
    private static final TieBreakRule RULE = new AlphabeticalTieBreak();

    // ─── nothing deferred ⇒ control is today's appendix and windowed is the same object

    @Test
    void withEveryLexicalRowProtectedControlIsTodaysAppendixAndWindowedIsTheSameObject() {
        Fixture f = singleSeed();

        GraphExpansionReranker.Windowed windowed = reranker.expandWindowed(f.seeds, f.lexical,
                ids(f.lexical), Set.of(), null, f.snapshot, ON, List.of(), RULE);
        GraphExpansionReranker.Appendix today = reranker.expandWithProvenance(f.seeds, f.lexical,
                Set.of(), null, f.snapshot, ON, List.of(), RULE);

        assertSameAppendix(windowed.control(), today);
        assertThat(windowed.windowed()).isSameAs(windowed.control());
    }

    // ─── deferred candidates are visible only to `windowed`

    @Test
    void deferredNeighboursAreInvisibleToControlAndVisibleToWindowed() {
        Fixture f = singleSeed();
        // Protect the seed and C3 (an in-window lexical copy); C5 and C6 are deep lexical copies.
        Set<String> protectedIds = Set.of("java.class:S", "java.class:C3");

        GraphExpansionReranker.Windowed windowed = reranker.expandWindowed(f.seeds, f.lexical,
                protectedIds, Set.of(), null, f.snapshot, ON, List.of(), RULE);
        GraphExpansionReranker.Appendix today = reranker.expandWithProvenance(f.seeds, f.lexical,
                Set.of(), null, f.snapshot, ON, List.of(), RULE);

        assertSameAppendix(windowed.control(), today);
        assertThat(ids(windowed.control().rows())).containsExactly(
                "java.class:C1", "java.class:C2", "java.class:C4", "java.class:C7");
        assertThat(ids(windowed.windowed().rows())).containsExactly(
                "java.class:C1", "java.class:C2", "java.class:C4", "java.class:C5", "java.class:C6",
                "java.class:C7");
        // The protected in-window copy is a candidate in neither selection.
        assertThat(ids(windowed.windowed().rows())).doesNotContain("java.class:C3");
        // `considered` is computed per selection, from the lists it was given (plan r1).
        assertThat(windowed.control().consideredCount()).isEqualTo(4);
        assertThat(windowed.windowed().consideredCount()).isEqualTo(6);
        assertThat(windowed.windowed().rows()).allMatch(r -> r.matchPhase() == MatchPhase.GRAPH);
    }

    @Test
    void controlIsTheSameWhicheverSelectionIsAskedForFirst() {
        Fixture f = singleSeed();
        Set<String> protectedIds = Set.of("java.class:S", "java.class:C3");

        GraphExpansionReranker.Windowed first = reranker.expandWindowed(f.seeds, f.lexical, protectedIds,
                Set.of(), null, f.snapshot, ON, List.of(), RULE);
        List<RankedResult> windowedFirst = first.windowed().rows();
        GraphExpansionReranker.Windowed second = reranker.expandWindowed(f.seeds, f.lexical, protectedIds,
                Set.of(), null, f.snapshot, ON, List.of(), RULE);

        assertThat(second.control().rows()).isEqualTo(first.control().rows());
        assertThat(second.windowed().rows()).isEqualTo(windowedFirst);
        assertSameAppendix(first.control(), reranker.expandWithProvenance(f.seeds, f.lexical, Set.of(),
                null, f.snapshot, ON, List.of(), RULE));
    }

    // ─── under cap pressure a deferred candidate takes a slot only in `windowed`

    @Test
    void underCapPressureWindowedKeepsEveryControlRowAndAddsTheDeferredOnes() {
        // Six lexical seeds × five EXACT callers = 30 candidates against MAX_INJECTED = 25. The two
        // highest-scoring callers (of P0) also have deep lexical copies. Diff gate r1 (Opus): a second
        // quota/cap over the mixed population pushed N_5_3 and N_5_4 out of the response entirely.
        List<Link> links = new ArrayList<>();
        List<RankedResult> seeds = new ArrayList<>();
        for (int s = 0; s < 6; s++) {
            String seedId = "java.class:P" + s;
            seeds.add(bm25(seedId, 0.9 - s * 0.1));
            for (int c = 0; c < 5; c++) {
                links.add(link("java.class:N_" + s + "_" + c, seedId, "calls", Confidence.EXACT));
            }
        }
        List<RankedResult> lexical = new ArrayList<>(seeds);
        lexical.add(bm25("java.class:N_0_0", 0.05));
        lexical.add(bm25("java.class:N_0_1", 0.04));
        GraphSnapshot snapshot = snapshot(links);

        GraphExpansionReranker.Windowed windowed = reranker.expandWindowed(seeds, lexical, ids(seeds),
                Set.of(), null, snapshot, ON, List.of(), RULE);

        assertSameAppendix(windowed.control(), reranker.expandWithProvenance(seeds, lexical, Set.of(),
                null, snapshot, ON, List.of(), RULE));
        assertThat(windowed.control().rows()).hasSize(GraphExpansionReranker.MAX_INJECTED);
        assertThat(ids(windowed.control().rows())).doesNotContain("java.class:N_0_0", "java.class:N_0_1");
        assertWindowedIsControlPlusDeferred(windowed, "java.class:N_0_0", "java.class:N_0_1");
        // The deferred rows sort ahead of every control row (P0 is the top seed), which is where they
        // can land inside the reserved block.
        assertThat(orderedIds(windowed.windowed().rows()).subList(0, 2))
                .containsExactly("java.class:N_0_0", "java.class:N_0_1");
        assertThat(windowed.control().consideredCount()).isEqualTo(28);
        assertThat(windowed.windowed().consideredCount()).isEqualTo(30);
    }

    @Test
    void aDeferredCandidateNeverTakesAQuotaSlotFromAPureRow() {
        // Diff gate r1 (Opus), the quota form: P0..P5 each have five pure EXACT callers, so 30 quota
        // winners and the 319 fill never runs. X, also a caller of P0, has a deep lexical copy and the
        // smallest id, so it sorts first in P0's list. Sharing P0's quota would evict P0's fifth pure
        // caller, a row control serves near the top of the appendix, from every page.
        List<Link> links = new ArrayList<>();
        List<RankedResult> seeds = new ArrayList<>();
        for (int s = 0; s < 6; s++) {
            String seedId = "java.class:P" + s;
            seeds.add(bm25(seedId, 0.9 - s * 0.1));
            for (int c = 0; c < 5; c++) {
                links.add(link("java.class:N_" + s + "_" + c, seedId, "calls", Confidence.EXACT));
            }
        }
        links.add(link("java.class:A_X", "java.class:P0", "calls", Confidence.EXACT));
        List<RankedResult> lexical = new ArrayList<>(seeds);
        lexical.add(bm25("java.class:A_X", 0.05));
        GraphSnapshot snapshot = snapshot(links);

        GraphExpansionReranker.Windowed windowed = reranker.expandWindowed(seeds, lexical, ids(seeds),
                Set.of(), null, snapshot, ON, List.of(), RULE);

        assertThat(ids(windowed.control().rows())).as("precondition: P0's fifth pure caller is served")
                .contains("java.class:N_0_4");
        assertWindowedIsControlPlusDeferred(windowed, "java.class:A_X");
    }

    /** {@code windowed} = control's rows in control's order, plus exactly {@code deferredIds}. */
    private static void assertWindowedIsControlPlusDeferred(GraphExpansionReranker.Windowed windowed,
            String... deferredIds) {
        List<String> windowedIds = orderedIds(windowed.windowed().rows());
        List<String> withoutDeferred = windowedIds.stream().filter(id -> !List.of(deferredIds).contains(id)).toList();
        assertThat(withoutDeferred).containsExactlyElementsOf(orderedIds(windowed.control().rows()));
        assertThat(windowedIds).contains(deferredIds).hasSize(windowed.control().rows().size() + deferredIds.length);
        for (RankedResult row : windowed.control().rows()) {
            assertThat(windowed.windowed().winningSeedByArtifactId().get(row.artifactId()))
                    .isEqualTo(windowed.control().winningSeedByArtifactId().get(row.artifactId()));
        }
    }

    // ─── multi-seed provenance on a deferred neighbour (TQ-001, pre-impl r1)

    @Test
    void aDeferredNeighbourReachedFromTwoSeedsKeepsTheWinningProvenance() {
        // Priority seed A (1.0) and lexical seed B (0.5) both reach N; N has a deep lexical copy.
        List<Link> links = List.of(
                link("java.class:N", "java.class:A", "calls", Confidence.EXACT),
                link("java.class:N", "java.class:B", "calls", Confidence.EXACT),
                link("java.class:M", "java.class:B", "calls", Confidence.EXACT));
        GraphSnapshot snapshot = snapshot(links);
        List<RankedResult> seeds = List.of(bm25("java.class:B", 0.5));
        List<RankedResult> lexical = List.of(bm25("java.class:B", 0.5), bm25("java.class:N", 0.01));
        List<RankedResult> priority = List.of(seed("java.class:A", 1.0));

        GraphExpansionReranker.Windowed windowed = reranker.expandWindowed(seeds, lexical,
                Set.of("java.class:B"), Set.of(), null, snapshot, ON, priority, RULE);

        assertSameAppendix(windowed.control(), reranker.expandWithProvenance(seeds, lexical, Set.of(),
                null, snapshot, ON, priority, RULE));
        assertThat(ids(windowed.control().rows())).containsExactly("java.class:M");
        assertThat(ids(windowed.windowed().rows())).containsExactly("java.class:N", "java.class:M");
        RankedResult n = windowed.windowed().rows().get(0);
        assertThat(n.seedSubjectId()).isEqualTo("java.class:A");
        assertThat(windowed.windowed().winningSeedByArtifactId())
                .containsEntry("java.class:N", "java.class:A")
                .containsEntry("java.class:M", "java.class:B");
    }

    @Test
    void anEmptyProtectedSetDefersEveryLexicalNeighbourButNeverTheSeedItself() {
        Fixture f = singleSeed();

        GraphExpansionReranker.Windowed windowed = reranker.expandWindowed(f.seeds, f.lexical, Set.of(),
                Set.of(), null, f.snapshot, ON, List.of(), RULE);

        assertThat(ids(windowed.windowed().rows())).containsExactly(
                "java.class:C1", "java.class:C2", "java.class:C3", "java.class:C4", "java.class:C5",
                "java.class:C6", "java.class:C7");
        assertSameAppendix(windowed.control(), reranker.expandWithProvenance(f.seeds, f.lexical,
                Set.of(), null, f.snapshot, ON, List.of(), RULE));
    }

    // ─────────────────────────────────────────── fixtures ──

    private record Fixture(List<RankedResult> seeds, List<RankedResult> lexical, GraphSnapshot snapshot) {
    }

    /** One seed S with seven EXACT callers; C3 is an in-window lexical row, C5 and C6 are deep ones. */
    private Fixture singleSeed() {
        List<Link> links = new ArrayList<>();
        for (int i = 1; i <= 7; i++) {
            links.add(link("java.class:C" + i, "java.class:S", "calls", Confidence.EXACT));
        }
        List<RankedResult> seeds = List.of(bm25("java.class:S", 0.9));
        List<RankedResult> lexical = List.of(bm25("java.class:S", 0.9), bm25("java.class:C3", 0.5),
                bm25("java.class:C5", 0.02), bm25("java.class:C6", 0.01));
        return new Fixture(seeds, lexical, snapshot(links));
    }

    private static void assertSameAppendix(GraphExpansionReranker.Appendix actual,
            GraphExpansionReranker.Appendix expected) {
        assertThat(actual.rows()).isEqualTo(expected.rows());
        assertThat(actual.winningSeedByArtifactId()).isEqualTo(expected.winningSeedByArtifactId());
        assertThat(actual.consideredCount()).isEqualTo(expected.consideredCount());
    }

    private static List<String> orderedIds(List<RankedResult> rows) {
        return rows.stream().map(RankedResult::artifactId).toList();
    }

    private static Set<String> ids(List<RankedResult> rows) {
        Set<String> ids = new LinkedHashSet<>();
        rows.forEach(r -> ids.add(r.artifactId()));
        return ids;
    }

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

    private static GraphSnapshot snapshot(List<Link> links) {
        Map<String, Artifact> artifacts = new LinkedHashMap<>();
        for (Link l : links) {
            artifacts.computeIfAbsent(l.sourceId(), GraphExpansionRerankerWindowedTest::artifact);
            artifacts.computeIfAbsent(l.targetId(), GraphExpansionRerankerWindowedTest::artifact);
        }
        return new GraphSnapshotStore().build("generation-1", "generation-1",
                new ArrayList<>(artifacts.values()), links);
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
