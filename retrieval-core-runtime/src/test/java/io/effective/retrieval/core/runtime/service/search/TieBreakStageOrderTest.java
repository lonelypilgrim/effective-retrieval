package io.effective.retrieval.core.runtime.service.search;

import static io.effective.retrieval.core.runtime.service.search.TieBreakFixtures.ON;
import static io.effective.retrieval.core.runtime.service.search.TieBreakFixtures.link;
import static io.effective.retrieval.core.runtime.service.search.TieBreakFixtures.seed;
import static io.effective.retrieval.core.runtime.service.search.TieBreakFixtures.snapshot;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 311 — oracles **O6** (D0's stage order is unchanged), **S4** (the bounds are unchanged) and
 * **S7** (provenance is untouched).
 *
 * <p>"D0 unchanged" is the claim easiest to assert aspirationally and hardest to falsify, so it is
 * asserted through observable consequences rather than by inspecting the pipeline: the candidate
 * population the quota sees, the exact sizes the two bounds admit, and the fact that every predicate
 * still runs where it ran. {@link #couplingIsCountedAcrossSeedsAtQuotaTime()} carries the RED — a
 * pure "the set entering the quota is unchanged" assertion holds on the pre-feature code too, since
 * the per-seed list was already untruncated there, and would have recorded no failure at all.
 */
class TieBreakStageOrderTest {

    private final GraphTraversalService traversal = new GraphTraversalService();
    private final GraphExpansionReranker reranker = new GraphExpansionReranker(traversal);
    private final TieBreakRule coupling = new SubjectCouplingTieBreak();

    // ------------------------------------------------------------------------------- O6, the RED

    @Test
    @DisplayName("O6: coupling is a request-wide count available AT the bounded selection, not seed-local")
    void couplingIsCountedAcrossSeedsAtQuotaTime() {
        // Research R1a: the bounded selection must read the GLOBAL degree. Within seed S1's own
        // candidate list, `zShared` and `aLocal*` are indistinguishable — both are one EXACT edge from
        // an EXACT seed, both score 1.0. The difference exists only ACROSS seeds.
        //
        // Feature 319 enlarged this fixture from six S1 callers to twenty-six, and the reason is that
        // the budget fill returns unused global-cap slots to the seed. At six callers nothing is
        // excluded any more, so `zShared` would survive whether or not the degree were counted
        // globally — the test would keep passing while having stopped testing R1a entirely. Contesting
        // the CAP instead of the quota restores the exclusion this assertion depends on, and does it
        // at the size feature 311 was actually motivated by.
        List<Link> links = new ArrayList<>();
        for (int i = 0; i < 25; i++) {
            links.add(link(String.format("java.class:aLocal%02d", i), "java.class:S1", "calls"));
        }
        links.add(link("java.class:zShared", "java.class:S1", "calls"));
        links.add(link("java.class:zShared", "java.class:S2", "calls"));
        links.add(link("java.class:zShared", "java.class:S3", "calls"));
        // S2/S3 carry only the shared caller, so nothing else competes for their allocation.
        GraphSnapshot snapshot = snapshot(links.toArray(new Link[0]));

        List<RankedResult> rows = expand(coupling,
                List.of(seed("java.class:S1", 1.0), seed("java.class:S2", 1.0), seed("java.class:S3", 1.0)),
                snapshot);

        // zShared has degree 3 and leads; the excluded candidate is `aLocal24`, the alphabetically-last
        // of the degree-1 group — NOT zShared, which a seed-local count would have dropped.
        assertThat(rows).hasSize(GraphExpansionReranker.MAX_INJECTED);
        assertThat(rows).extracting(RankedResult::artifactId)
                .startsWith("java.class:zShared")
                .doesNotContain("java.class:aLocal24");
    }

    // ------------------------------------------------------------------------------- O6, the set

    @Test
    @DisplayName("O6: every D0 predicate still runs, and still runs before the quota can spend a slot")
    void everyPredicateStillRunsBeforeTheQuota() {
        // A fixture in which each predicate has exactly one victim, and the survivors are few enough
        // that the quota does NOT bind — so if any predicate had moved after the quota, its victim
        // would appear in the output.
        List<Artifact> artifacts = new ArrayList<>();
        artifacts.add(TieBreakFixtures.artifact("java.class:S"));
        artifacts.add(TieBreakFixtures.artifact("java.class:Survivor"));
        artifacts.add(TieBreakFixtures.artifact("java.class:LexicalDup"));
        artifacts.add(kindArtifact("java.method:WrongKind"));
        artifacts.add(moduleArtifact("java.class:WrongModule"));
        artifacts.add(TieBreakFixtures.artifact("java.class:LowConfidence"));
        // (no artifact for java.class:Dangling — that IS the dangling case)

        List<Link> links = List.of(
                link("java.class:Survivor", "java.class:S", "calls"),
                link("java.class:LexicalDup", "java.class:S", "calls"),
                link("java.method:WrongKind", "java.class:S", "calls"),
                link("java.class:WrongModule", "java.class:S", "calls"),
                link("java.class:Dangling", "java.class:S", "calls"),
                inferredLink("java.class:LowConfidence", "java.class:S"));
        GraphSnapshot snapshot = new GraphSnapshotStore()
                .build("generation-1", "generation-1", artifacts, links);

        List<RankedResult> seeds = List.of(seed("java.class:S", 1.0));
        List<RankedResult> lexical = List.of(seed("java.class:S", 1.0), lexicalRow("java.class:LexicalDup"));

        List<RankedResult> rows = reranker.expandWithProvenance(seeds, lexical,
                        Set.of("java.class"), "root", snapshot, ON, List.of(), coupling)
                .rows();

        // Dangling (D7), WrongKind + WrongModule (D2b) and LexicalDup (D6) are each dropped by their
        // own predicate, all of them before the quota. LowConfidence survives at the DEFAULT floor —
        // the floor is exercised separately below, because no Confidence level sits below 0.55 and
        // feature 280 deliberately made the floor injectable rather than invent one (FR-004).
        assertThat(rows).extracting(RankedResult::artifactId)
                .containsExactly("java.class:Survivor", "java.class:LowConfidence");

        // D3, at a raised floor: the same fixture, same stage order, one more victim.
        List<RankedResult> floored = new GraphExpansionReranker(traversal, 0.9)
                .expandWithProvenance(seeds, lexical, Set.of("java.class"), "root", snapshot, ON,
                        List.of(), coupling)
                .rows();
        assertThat(floored).extracting(RankedResult::artifactId).containsExactly("java.class:Survivor");
    }

    // --------------------------------------------------------------------------------------- S4

    @Test
    @DisplayName("S4: the bounds keep their values — the rule changes WHICH, never HOW MANY")
    void boundsAreUnchanged() {
        assertThat(GraphExpansionReranker.MAX_SEEDS).isEqualTo(15);
        assertThat(GraphExpansionReranker.MAX_HOPS).isEqualTo(1);
        assertThat(GraphExpansionReranker.MAX_PER_SEED).isEqualTo(5);
        assertThat(GraphExpansionReranker.MAX_INJECTED).isEqualTo(25);
        assertThat(GraphExpansionReranker.DEFAULT_MIN_EDGE_CONFIDENCE).isEqualTo(0.55);
    }

    @Test
    @DisplayName("S4: the global cap still admits exactly MAX_INJECTED under both rules")
    void theGlobalCapStillAdmitsExactlyTwentyFive() {
        // 40 callers of one seed spread over 10 seeds (4 each) so the per-seed quota does not bind at
        // 5... it would; use 10 seeds × 4 callers = 40 candidates, quota 5 admits all 4 per seed.
        List<Link> links = new ArrayList<>();
        List<RankedResult> seeds = new ArrayList<>();
        for (int s = 0; s < 10; s++) {
            seeds.add(seed("java.class:S" + s, 1.0));
            for (int i = 0; i < 4; i++) {
                links.add(link("java.class:c" + s + "_" + i, "java.class:S" + s, "calls"));
            }
        }
        GraphSnapshot snapshot = snapshot(links.toArray(new Link[0]));

        assertThat(expand(coupling, seeds, snapshot)).hasSize(25);
        assertThat(expand(new AlphabeticalTieBreak(), seeds, snapshot)).hasSize(25);
    }

    // --------------------------------------------------------------------------------------- S7

    @Test
    @DisplayName("S7: provenance and seedSubjectId stamping are unchanged by the rule")
    void provenanceIsUntouched() {
        // A candidate reachable from two seeds. The multi-seed merge is a PROVENANCE decision, not a
        // membership one — it must credit the same seed regardless of which rule ordered the row.
        GraphSnapshot snapshot = snapshot(
                link("java.class:Shared", "java.class:aFirstSeed", "calls"),
                link("java.class:Shared", "java.class:bSecondSeed", "calls"));
        List<RankedResult> seeds =
                List.of(seed("java.class:aFirstSeed", 1.0), seed("java.class:bSecondSeed", 1.0));

        GraphExpansionReranker.Appendix byCoupling = reranker.expandWithProvenance(seeds, seeds,
                Set.of(), null, snapshot, ON, List.of(), coupling);
        GraphExpansionReranker.Appendix byAlpha = reranker.expandWithProvenance(seeds, seeds,
                Set.of(), null, snapshot, ON, List.of(), new AlphabeticalTieBreak());

        // Same winner, same credited seed (the lower-sorting seed artifactId wins the tie), same
        // explanation — the rule reordered nothing about provenance.
        assertThat(byCoupling.winningSeedByArtifactId())
                .isEqualTo(Map.of("java.class:Shared", "java.class:aFirstSeed"));
        assertThat(byAlpha.winningSeedByArtifactId()).isEqualTo(byCoupling.winningSeedByArtifactId());
        assertThat(byCoupling.rows()).extracting(RankedResult::explanation)
                .isEqualTo(byAlpha.rows().stream().map(RankedResult::explanation).toList());
    }

    // ------------------------------------------------------------------------------------ helpers

    private List<RankedResult> expand(TieBreakRule rule, List<RankedResult> seeds, GraphSnapshot snapshot) {
        return reranker.expandWithProvenance(seeds, seeds, Set.of(), null, snapshot, ON, List.of(), rule)
                .rows();
    }

    private static RankedResult lexicalRow(String artifactId) {
        return new RankedResult(artifactId, artifactId, artifactId, "", MatchPhase.BM25, 2, 0.4,
                List.of("text"), "src/L.java", true, "bm25", Confidence.HEURISTIC, List.of(),
                "java.class", "root", null, null, null);
    }

    private static Artifact kindArtifact(String id) {
        String name = id.substring(id.indexOf(':') + 1);
        return new Artifact(id, "java.method", "root", name, name, "s", "", "src/" + name + ".java",
                Map.of(), "test", "generation-1",
                List.of(new Evidence("test", "src/" + name + ".java", 1, 1, id, "f", Confidence.EXACT)));
    }

    private static Artifact moduleArtifact(String id) {
        String name = id.substring(id.indexOf(':') + 1);
        return new Artifact(id, "java.class", "other-module", name, name, "s", "",
                "src/" + name + ".java", Map.of(), "test", "generation-1",
                List.of(new Evidence("test", "src/" + name + ".java", 1, 1, id, "f", Confidence.EXACT)));
    }

    /**
     * An INFERRED (0.85) edge. Every {@link Confidence} level sits at or above the 0.55 default floor
     * — HEURISTIC IS 0.55 and the floor is strictly-below — so the exclusion arm cannot be reached by
     * inventing a weaker level. Feature 280 made the floor injectable for exactly this reason
     * (FR-004 forbids new Confidence values), and this fixture uses that seam.
     */
    private static Link inferredLink(String source, String target) {
        Evidence evidence = new Evidence("test", "src/G.java", 1, 1, source, "f", Confidence.INFERRED);
        return new Link(source + "|calls|" + target, source, target, "calls", Confidence.INFERRED,
                "fixture", Map.of(), "test", "generation-1", List.of(evidence));
    }
}
