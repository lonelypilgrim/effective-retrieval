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
 * Feature 280 (Phase 3, T009–T021): exact-assertion fixture suite for the stateless
 * {@link GraphExpansionReranker}. Each test pins one behaviour class of the canonical D0 pipeline.
 */
class GraphExpansionRerankerTest {
    private final GraphTraversalService traversal = new GraphTraversalService();
    private final GraphExpansionReranker reranker = new GraphExpansionReranker(traversal);
    private static final RetrievalControls ON = RetrievalControls.defaults().withGraphExpand(true);
    private static final RetrievalControls OFF = RetrievalControls.defaults();

    // ─────────────────────────────────────────── T009: reverse direction ──

    @Test
    void expandsReverseCallersNotForwardCallees() {
        // A --calls--> B, and C --calls--> A. Seed = A. The appendix is the CALLERS of A = {C} (reverse).
        // B (what A calls) must NOT appear.
        GraphSnapshot snapshot = snapshot(
                link("java.class:A", "java.class:B", "calls", Confidence.EXACT),
                link("java.class:C", "java.class:A", "calls", Confidence.EXACT));

        List<RankedResult> appendix = expand(seeds(seed("java.class:A", 0.9)), snapshot, ON);

        assertThat(appendix).extracting(RankedResult::artifactId).containsExactly("java.class:C");
        assertThat(appendix).allMatch(r -> r.matchPhase() == MatchPhase.GRAPH);
    }

    // ─────────────────────────────────────── T011: confidence decay ──

    @Test
    void ordersByConfidenceWeightDecayWithExactScoreValues() {
        // Seed S (score 1.0). Four callers each via a different-confidence calls edge.
        GraphSnapshot snapshot = snapshot(
                link("java.class:Exact", "java.class:S", "calls", Confidence.EXACT),
                link("java.class:Inferred", "java.class:S", "calls", Confidence.INFERRED),
                link("java.class:Heuristic", "java.class:S", "calls", Confidence.HEURISTIC),
                link("java.class:Manual", "java.class:S", "calls", Confidence.MANUAL));

        List<RankedResult> appendix = expand(seeds(seed("java.class:S", 1.0)), snapshot, ON);

        // EXACT(×1.0) and MANUAL(×1.0) both score 1.0 ⇒ tie broken by artifactId asc (Exact < Manual),
        // then INFERRED(×0.85), then HEURISTIC(×0.55).
        assertThat(appendix).extracting(RankedResult::artifactId)
                .containsExactly("java.class:Exact", "java.class:Manual", "java.class:Inferred",
                        "java.class:Heuristic");
        assertThat(appendix).extracting(RankedResult::score)
                .containsExactly(1.0, 1.0, 0.85, 0.55);
        assertThat(appendix).extracting(RankedResult::confidence)
                .containsExactly(Confidence.EXACT, Confidence.MANUAL, Confidence.INFERRED, Confidence.HEURISTIC);
    }

    // ─────────────────────────────────────────────────── T012: floor ──

    @Test
    void floorIsInertAtDefaultButExcludesAtRaisedFloor() {
        GraphSnapshot snapshot = snapshot(
                link("java.class:Exact", "java.class:S", "calls", Confidence.EXACT),
                link("java.class:Inferred", "java.class:S", "calls", Confidence.INFERRED),
                link("java.class:Heuristic", "java.class:S", "calls", Confidence.HEURISTIC));

        // Default floor (0.55): all three KEPT (HEURISTIC at exactly 0.55 is admitted — strictly below).
        List<RankedResult> defaultFloor = expand(seeds(seed("java.class:S", 1.0)), snapshot, ON);
        assertThat(defaultFloor).extracting(RankedResult::artifactId)
                .containsExactly("java.class:Exact", "java.class:Inferred", "java.class:Heuristic");

        // Raised floor (0.90): HEURISTIC(0.55) and INFERRED(0.85) excluded; only EXACT(1.0) survives.
        GraphExpansionReranker strict = new GraphExpansionReranker(traversal, 0.90);
        List<RankedResult> raisedFloor = expand(strict, seeds(seed("java.class:S", 1.0)), snapshot, ON);
        assertThat(raisedFloor).extracting(RankedResult::artifactId).containsExactly("java.class:Exact");
    }

    // ─────────────────────────────────── T013: per-seed quota ──

    @Test
    void hubSeedContributesAtMostMaxPerSeedLowestArtifactIdSurvivorsNonHubNotCrowded() {
        // Hub seed H has 7 EXACT callers (all tied at score 1.0). Non-hub seed N has one caller.
        List<Link> links = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            links.add(link("java.class:H" + i, "java.class:H", "calls", Confidence.EXACT));
        }
        links.add(link("java.class:NCaller", "java.class:N", "calls", Confidence.EXACT));
        GraphSnapshot snapshot = snapshot(links.toArray(new Link[0]));

        List<RankedResult> appendix = expand(
                seeds(seed("java.class:H", 1.0), seed("java.class:N", 0.9)), snapshot, ON);

        List<String> ids = appendix.stream().map(RankedResult::artifactId).toList();
        // The quota ALLOCATES: the hub's five lowest-artifactId survivors are admitted first.
        assertThat(ids).contains("java.class:H0", "java.class:H1", "java.class:H2", "java.class:H3",
                "java.class:H4");
        // ...and the property this test exists for holds: the hub does NOT crowd out the non-hub
        // seed's single caller. That is what "at most MAX_PER_SEED" was protecting, and it is
        // asserted directly rather than through the quota that used to imply it.
        assertThat(ids).contains("java.class:NCaller");

        // Feature 319 (ROADMAP #85): H5 and H6 are now ALSO admitted, and that is the change, not a
        // regression. They arrive through the budget fill, strictly after fairness has been served —
        // eight rows against a global cap of twenty-five, so nothing competed for their slots. The
        // old assertion said `doesNotContain(H5, H6)`, which encoded the quota rather than the
        // guarantee; keeping it would have required the appendix to withhold two known-correct
        // EXACT-confidence rows while seventeen response slots sat empty, which is precisely the
        // defect this feature was opened to fix.
        assertThat(ids).contains("java.class:H5", "java.class:H6");
    }

    @Test
    void theBudgetFillNeverDisplacesAFairlyAllocatedRowWhenTheCapIsContested() {
        // The other side of the fill, and the one that would matter if it were wrong: when the quota
        // pass ALREADY fills the global cap, there is no spare capacity and the fill must add nothing.
        // Six hub seeds with seven callers each ⇒ 30 quota-admitted candidates against a cap of 25, so
        // every leftover must be refused. Without this, "fill the spare slots" could quietly become
        // "let the biggest hub take the page".
        List<Link> links = new ArrayList<>();
        List<RankedResult> seeds = new ArrayList<>();
        for (int s = 0; s < 6; s++) {
            String seedId = "java.class:Seed" + s;
            seeds.add(seed(seedId, 0.9 - s * 0.1));
            for (int c = 0; c < 7; c++) {
                links.add(link("java.class:N_" + s + "_" + c, seedId, "calls", Confidence.EXACT));
            }
        }
        GraphSnapshot snapshot = snapshot(links.toArray(new Link[0]));

        List<RankedResult> appendix = expand(seeds, snapshot, ON);

        assertThat(appendix).hasSize(GraphExpansionReranker.MAX_INJECTED);
        // Seeds 0-4 still contributed. Seed 5 does NOT, and that is the CAP rather than the fill:
        // six seeds × seven callers is 42 candidates and the quota admits 30, so the cap's
        // lowest-scoring five rows — all of seed 5's, scored 0.4 — are truncated. The loop stops at
        // s < 5 for that reason. What this asserts is the property that matters: no seed's leftovers
        // evicted another seed's fairly allocated rows, because leftovers are only ever ADDED into
        // spare capacity, and here there is none.
        for (int s = 0; s < 5; s++) {
            int seedIndex = s;
            assertThat(appendix).extracting(RankedResult::artifactId)
                    .as("seed %d keeps its quota allocation under contention", seedIndex)
                    .anyMatch(id -> id.startsWith("java.class:N_" + seedIndex + "_"));
        }
    }

    // ──────────────────────────────── T014: global cap truncation ──

    @Test
    void globalCapKeepsTopMaxInjectedByTotalOrderSingleGlobalSort() {
        // 6 seeds each with up to MAX_PER_SEED callers ⇒ post-quota union > MAX_INJECTED(25).
        // Score each caller distinctly so the global top-25 is unambiguous.
        List<Link> links = new ArrayList<>();
        List<RankedResult> seeds = new ArrayList<>();
        // 6 seeds, 5 callers each = 30 candidates; seed scores chosen so caller scores are all distinct.
        for (int s = 0; s < 6; s++) {
            String seedId = "java.class:Seed" + s;
            double seedScore = 0.9 - s * 0.1; // 0.9, 0.8, ... 0.4 — all EXACT edges ⇒ caller score = seedScore
            seeds.add(seed(seedId, seedScore));
            for (int c = 0; c < 5; c++) {
                links.add(link("java.class:N_" + s + "_" + c, seedId, "calls", Confidence.EXACT));
            }
        }
        GraphSnapshot snapshot = snapshot(links.toArray(new Link[0]));

        List<RankedResult> appendix = expand(seeds, snapshot, ON);

        assertThat(appendix).hasSize(GraphExpansionReranker.MAX_INJECTED);
        // The 5 lowest-scored callers (Seed5's, score 0.4) are truncated; Seed4's (0.5) survive.
        assertThat(appendix).extracting(RankedResult::artifactId)
                .doesNotContain("java.class:N_5_0", "java.class:N_5_4");
        assertThat(appendix).extracting(RankedResult::artifactId)
                .contains("java.class:N_4_0", "java.class:N_0_0");
        // Sorted strictly by the total order (score desc then artifactId asc).
        assertThat(appendix).isSortedAccordingTo((a, b) -> {
            int byScore = Double.compare(b.score(), a.score());
            return byScore != 0 ? byScore : a.artifactId().compareTo(b.artifactId());
        });
    }

    // ─────────────────────────────────────────── T015: dedup ──

    @Test
    void neighbourAlreadyInLexicalBlockIsNotAppended() {
        GraphSnapshot snapshot = snapshot(
                link("java.class:Caller", "java.class:S", "calls", Confidence.EXACT));
        // Caller is ALSO a lexical row ⇒ must not be re-appended.
        List<RankedResult> suppressed = seeds(seed("java.class:S", 0.9), seed("java.class:Caller", 0.4));

        List<RankedResult> appendix = expand(suppressed, snapshot, ON);

        assertThat(appendix).extracting(RankedResult::artifactId).doesNotContain("java.class:Caller");
    }

    @Test
    void multiSeedTiedScoreKeepsProvenanceFromLowerSeedArtifactId() {
        // N is a caller of BOTH seed Alpha and seed Beta, via EXACT edges, both seeds score 0.8 ⇒ tied.
        GraphSnapshot snapshot = snapshot(
                link("java.class:N", "java.class:Alpha", "calls", Confidence.EXACT),
                link("java.class:N", "java.class:Beta", "calls", Confidence.EXACT));

        List<RankedResult> appendix = expand(
                seeds(seed("java.class:Beta", 0.8), seed("java.class:Alpha", 0.8)), snapshot, ON);

        assertThat(appendix).extracting(RankedResult::artifactId).containsExactly("java.class:N");
        // Tie broken by seed artifactId asc ⇒ Alpha wins the provenance, despite Beta iterating first.
        assertThat(appendix.get(0).explanation())
                .isEqualTo("graph-expanded from java.class:Alpha via calls (EXACT)");
    }

    @Test
    void multiSeedUnequalScoreKeepsHigherScoreProvenanceRegardlessOfSeedId() {
        // N caller of seed Zeta (score 0.9, EXACT ⇒ 0.9) and seed Alpha (score 0.5, EXACT ⇒ 0.5).
        // The higher-score row wins even though Zeta's artifactId sorts AFTER Alpha's.
        GraphSnapshot snapshot = snapshot(
                link("java.class:N", "java.class:Zeta", "calls", Confidence.EXACT),
                link("java.class:N", "java.class:Alpha", "calls", Confidence.EXACT));

        List<RankedResult> appendix = expand(
                seeds(seed("java.class:Alpha", 0.5), seed("java.class:Zeta", 0.9)), snapshot, ON);

        assertThat(appendix).extracting(RankedResult::artifactId).containsExactly("java.class:N");
        assertThat(appendix.get(0).score()).isEqualTo(0.9);
        assertThat(appendix.get(0).explanation())
                .isEqualTo("graph-expanded from java.class:Zeta via calls (EXACT)");
    }

    // ──────────────────────────── T016: evidence resolved / locationless ──

    @Test
    void resolvableLocationYieldsEvidenceAvailableTrue() {
        GraphSnapshot snapshot = snapshot(
                link("java.class:Caller", "java.class:S", "calls", Confidence.EXACT));

        List<RankedResult> appendix = expand(seeds(seed("java.class:S", 0.9)), snapshot, ON);

        assertThat(appendix).hasSize(1);
        assertThat(appendix.get(0).sourceLocation()).isNotBlank();
        assertThat(appendix.get(0).evidenceAvailable()).isTrue();
    }

    @Test
    void locationlessNeighbourKeptWithEvidenceAvailableFalse() {
        // Caller artifact present but with a BLANK sourceLocation ⇒ row KEPT, evidenceAvailable=false.
        Artifact locationless = new Artifact("java.class:Caller", "java.class", "root", "Caller", "Caller",
                "summary", "", "", Map.of(), "test", "generation-1",
                List.of(new Evidence("test", "src/X.java", 1, 1, "Caller", "fixture", Confidence.EXACT)));
        GraphSnapshot snapshot = snapshotWith(
                List.of(locationless, artifact("java.class:S")),
                List.of(link("java.class:Caller", "java.class:S", "calls", Confidence.EXACT)));

        List<RankedResult> appendix = expand(seeds(seed("java.class:S", 0.9)), snapshot, ON);

        assertThat(appendix).extracting(RankedResult::artifactId).containsExactly("java.class:Caller");
        assertThat(appendix.get(0).sourceLocation()).isBlank();
        assertThat(appendix.get(0).evidenceAvailable()).isFalse();
    }

    // ─────────────────────────────────────────── T017: dangling ──

    @Test
    void reverseEdgeToAbsentNeighbourIsDropped() {
        // Build a snapshot where the only artifacts are S and Present; the link from Ghost is dropped at
        // snapshot build (endpoints must exist), so we instead assert via a present-but-then we confirm no
        // GRAPH row references a non-existent artifact by construction. Use a snapshot whose traversal can
        // surface a hop id absent from artifacts: a dangling link captured but endpoint missing is rejected
        // by the builder, so we assert the post-filter invariant: every appended id resolves in the snapshot.
        GraphSnapshot snapshot = snapshot(
                link("java.class:Present", "java.class:S", "calls", Confidence.EXACT));

        List<RankedResult> appendix = expand(seeds(seed("java.class:S", 0.9)), snapshot, ON);

        assertThat(appendix).allMatch(r -> snapshot.artifact(r.artifactId()).isPresent());
    }

    // ─────────────────────────────── T010: appendix trails lexical ──

    @Test
    void graphRowTrailsLexicalRowViaPhaseMajorSort() {
        // A high-confidence GRAPH row must still trail a LOW-score BM25 lexical row: the appendix is
        // appended AFTER the lexical block; GRAPH phase sorts last. This reranker returns ONLY the appendix
        // (rank-numbered after the lexical block), so we assert ranks begin after the lexical count and the
        // phase is GRAPH (the seam concatenates lexical ++ appendix).
        GraphSnapshot snapshot = snapshot(
                link("java.class:Caller", "java.class:S", "calls", Confidence.EXACT));
        List<RankedResult> suppressed = seeds(bm25("java.class:S", 0.1));

        List<RankedResult> appendix = expand(suppressed, snapshot, ON);

        assertThat(appendix).hasSize(1);
        assertThat(appendix.get(0).matchPhase()).isEqualTo(MatchPhase.GRAPH);
        assertThat(appendix.get(0).rank()).isGreaterThan(suppressed.size());
    }

    // ─────────────────────────────── T018: provenance template ──

    @Test
    void provenanceTemplateAndFieldsAreExact() {
        GraphSnapshot snapshot = snapshot(
                link("java.class:Caller", "java.class:S", "injects", Confidence.INFERRED));

        List<RankedResult> appendix = expand(seeds(seed("java.class:S", 0.9)), snapshot, ON);

        assertThat(appendix).hasSize(1);
        assertThat(appendix.get(0).explanation())
                .isEqualTo("graph-expanded from java.class:S via injects (INFERRED)");
        // Provenance record carries the seed/linkType/confidence/hopDistance.
        ExpansionProvenance prov = new ExpansionProvenance("java.class:S", 0.9, "injects",
                Confidence.INFERRED, 1);
        assertThat(prov.seedArtifactId()).isEqualTo("java.class:S");
        assertThat(prov.linkType()).isEqualTo("injects");
        assertThat(prov.hopConfidence()).isEqualTo(Confidence.INFERRED);
        assertThat(prov.hopDistance()).isEqualTo(1);
        assertThat(prov.explanation()).isEqualTo("graph-expanded from java.class:S via injects (INFERRED)");
    }

    // ─────────────────────────────────────────── T019: determinism ──

    @Test
    void repeatedExpandIsByteIdenticalAcrossEveryPerRowField() {
        List<Link> links = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            links.add(link("java.class:N" + i, "java.class:S", "calls",
                    i % 2 == 0 ? Confidence.EXACT : Confidence.INFERRED));
        }
        GraphSnapshot snapshot = snapshot(links.toArray(new Link[0]));

        List<RankedResult> first = expand(seeds(seed("java.class:S", 0.9)), snapshot, ON);
        List<RankedResult> second = expand(seeds(seed("java.class:S", 0.9)), snapshot, ON);

        assertThat(second).isEqualTo(first);
        assertThat(second).extracting(RankedResult::artifactId)
                .isEqualTo(first.stream().map(RankedResult::artifactId).toList());
    }

    // ─────────────────────────────────────────────── T020: scope ──

    @Test
    void onlyScopedLinkTypesAreExpandedNoReadsOrWrites() {
        GraphSnapshot snapshot = snapshot(
                link("java.class:Caller", "java.class:S", "calls", Confidence.EXACT),
                link("java.class:Injector", "java.class:S", "injects", Confidence.EXACT),
                link("java.class:Reader", "java.class:S", "reads", Confidence.EXACT),
                link("java.class:Writer", "java.class:S", "writes", Confidence.EXACT));

        List<RankedResult> appendix = expand(seeds(seed("java.class:S", 0.9)), snapshot, ON);

        assertThat(appendix).extracting(RankedResult::artifactId)
                .containsExactlyInAnyOrder("java.class:Caller", "java.class:Injector");
        assertThat(appendix).extracting(RankedResult::artifactId)
                .doesNotContain("java.class:Reader", "java.class:Writer");
    }

    // ──────────────────────── T021: dedup-then-cap oracle ──

    @Test
    void capRunsAfterDedupSoDuplicatesNeverConsumeCapSlots() {
        // Union pressure > MAX_INJECTED AND lexical overlap AND a multi-seed tie, all at once.
        // 5 expanded seeds, each with EXACTLY MAX_PER_SEED(5) distinct UNIQUE callers (25 distinct), each
        // at a distinct score so the global top-25 ordering is total. PLUS a shared caller reached from two
        // seeds (a multi-seed dup) AND a caller that is also a lexical row (lexical dedup). Cap-AFTER-dedup
        // ⇒ neither the duplicate nor the lexical-overlap consumes a cap slot, so the survivors are the
        // top-MAX_INJECTED DISTINCT neighbours by total order — the LOWEST-score unique caller is truncated.
        List<Link> links = new ArrayList<>();
        List<RankedResult> suppressed = new ArrayList<>();
        for (int s = 0; s < 5; s++) {
            String seedId = "java.class:Seed" + s;
            suppressed.add(seed(seedId, 0.9 - s * 0.1)); // 0.9, 0.8, 0.7, 0.6, 0.5 (all EXACT ⇒ caller score)
            for (int c = 0; c < 5; c++) {
                links.add(link("java.class:U_" + s + "_" + c, seedId, "calls", Confidence.EXACT));
            }
        }
        // A multi-seed duplicate (Shared reached from Seed3 and Seed4) — collapses to ONE row.
        links.add(link("java.class:Shared", "java.class:Seed3", "calls", Confidence.EXACT));
        links.add(link("java.class:Shared", "java.class:Seed4", "calls", Confidence.EXACT));
        // A lexical-overlap caller — dropped entirely (never appended).
        links.add(link("java.class:LexDup", "java.class:Seed0", "calls", Confidence.EXACT));
        suppressed.add(bm25("java.class:LexDup", 0.05));
        GraphSnapshot snapshot = snapshot(links.toArray(new Link[0]));

        List<RankedResult> appendix = expand(suppressed, snapshot, ON);

        List<String> ids = appendix.stream().map(RankedResult::artifactId).toList();
        // Bounded by the global cap.
        assertThat(appendix.size()).isLessThanOrEqualTo(GraphExpansionReranker.MAX_INJECTED);
        // The lexical-overlap neighbour never appears (lexical dedup before cap).
        assertThat(ids).doesNotContain("java.class:LexDup");
        // The multi-seed duplicate appears at most once (multi-seed dedup before cap).
        assertThat(ids.stream().filter("java.class:Shared"::equals).count()).isLessThanOrEqualTo(1);
        // No duplicate ids overall.
        assertThat(ids).doesNotHaveDuplicates();
        // Cap truncates the lowest-score unique callers (Seed4's, lowest seed score): had the lexical-overlap
        // or the duplicate wrongly consumed a cap slot, MORE distinct unique callers would be truncated.
        assertThat(ids).contains("java.class:U_0_0"); // highest-score seed's caller survives
    }

    // ─────────────────────────────────── default-off + skip ──

    @Test
    void graphExpandOffReturnsEmptyAppendix() {
        GraphSnapshot snapshot = snapshot(
                link("java.class:Caller", "java.class:S", "calls", Confidence.EXACT));
        assertThat(expand(seeds(seed("java.class:S", 0.9)), snapshot, OFF)).isEmpty();
    }

    @Test
    void nullSnapshotReturnsEmptyAppendix() {
        assertThat(expand(seeds(seed("java.class:S", 0.9)), null, ON)).isEmpty();
    }

    @Test
    void healthySnapshotWithNoQualifyingNeighboursReturnsEmptyAppendix() {
        GraphSnapshot snapshot = snapshot(
                link("java.class:Reader", "java.class:S", "reads", Confidence.EXACT));
        assertThat(expand(seeds(seed("java.class:S", 0.9)), snapshot, ON)).isEmpty();
    }

    // ─── T040b: the MAX_SEEDS window (15) bounds which seeds expand ──

    @Test
    void onlyTopMaxSeedsExpandSeedBeyondTheWindowDoesNotExpand() {
        // MAX_SEEDS=15: the 15th seed (index 14) HAS a reverse caller and expands; the 16th seed (index 15)
        // also has a reverse caller but is OUTSIDE the window and does NOT expand. This pins the tuned
        // top-N constant that the OpenMRS gate required (the named class seed ranks ~11th on the multi-word
        // moat queries, so a top-5 window missed it; 15 captures it).
        List<RankedResult> seedRows = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        for (int i = 0; i < GraphExpansionReranker.MAX_SEEDS + 1; i++) {
            // Lexically descending score so the iteration order is the seed order; each seed has one caller.
            seedRows.add(seed("java.class:S" + String.format("%02d", i), 0.9 - i * 0.01));
            links.add(link("java.class:C" + String.format("%02d", i), "java.class:S" + String.format("%02d", i),
                    "calls", Confidence.EXACT));
        }
        GraphSnapshot snapshot = snapshot(links.toArray(new Link[0]));

        List<RankedResult> appendix = reranker.expand(seedRows, seedRows, Set.of(), null, snapshot, ON);

        List<String> ids = appendix.stream().map(RankedResult::artifactId).toList();
        // The in-window seeds' callers are present (C00..C14); the out-of-window seed's caller (C15) is not.
        assertThat(ids).contains("java.class:C00", "java.class:C14");
        assertThat(ids).doesNotContain("java.class:C15");
        assertThat(appendix).hasSize(GraphExpansionReranker.MAX_SEEDS);
    }

    // ─── T036: kind-excluded seed still drives expansion (FR-002/FR-002c) ──

    @Test
    void kindExcludedSeedStillDrivesExpansionAndRequestedKindNeighboursAreInjected() {
        // The recall-critical pattern: a java.class seed whose kind is EXCLUDED by the active kindFilter
        // (test.junit.method), so it is absent from the user-visible lexicalRows — yet it IS in the
        // pre-kindFilter seedRows and has reverse `tests` neighbours of the requested kind. Those
        // neighbours MUST be injected (FR-002c seeds from seedRows; FR-002b passes the requested kind).
        GraphSnapshot snapshot = snapshot(
                link("test.junit.method:CoversA", "java.class:Seed", "tests", Confidence.EXACT),
                link("test.junit.method:CoversB", "java.class:Seed", "tests", Confidence.INFERRED));
        // seedRows = the pre-kindFilter candidate (the class). lexicalRows = empty (the class is filtered out).
        List<RankedResult> seedRows = seeds(seed("java.class:Seed", 0.9));
        List<RankedResult> lexicalRows = List.of();

        List<RankedResult> appendix = reranker.expand(seedRows, lexicalRows,
                Set.of("test.junit.method"), null, snapshot, ON);

        assertThat(appendix).extracting(RankedResult::artifactId)
                .containsExactly("test.junit.method:CoversA", "test.junit.method:CoversB");
        assertThat(appendix).allMatch(r -> r.matchPhase() == MatchPhase.GRAPH);
        // Rank starts after the (empty) lexical block.
        assertThat(appendix.get(0).rank()).isEqualTo(1);
        assertThat(appendix.get(0).explanation())
                .isEqualTo("graph-expanded from java.class:Seed via tests (EXACT)");
    }

    // ─── T037: active-filter guard (FR-002b) — precise control non-dilution ──

    @Test
    void preciseControlMismatchedKindNeighboursInjectNothing() {
        // ctrl: kindFilter=java.interface against an interface seed whose reverse neighbours are
        // callers (java.method) and tests (test.junit.method) — a DIFFERENT kind than requested.
        // ALL must be dropped (zero injected) so a precise lookup is not diluted.
        GraphSnapshot snapshot = snapshot(
                link("test.junit.method:Cover", "java.interface:Svc", "tests", Confidence.EXACT),
                link("java.method:Caller", "java.interface:Svc", "calls", Confidence.EXACT));
        List<RankedResult> rows = seeds(seed("java.interface:Svc", 0.9));

        List<RankedResult> appendix = reranker.expand(rows, rows,
                Set.of("java.interface"), null, snapshot, ON);

        assertThat(appendix).isEmpty();
    }

    @Test
    void positiveKindArmInjectsOnlyRequestedKindDropsOthers() {
        // activeKinds={test.junit.method}: the test-method neighbour is injected; the java.method caller
        // (different kind) is dropped.
        GraphSnapshot snapshot = snapshot(
                link("test.junit.method:Cover", "java.class:Seed", "tests", Confidence.EXACT),
                link("java.method:Caller", "java.class:Seed", "calls", Confidence.EXACT));
        List<RankedResult> rows = seeds(seed("java.class:Seed", 0.9));

        List<RankedResult> appendix = reranker.expand(rows, rows,
                Set.of("test.junit.method"), null, snapshot, ON);

        assertThat(appendix).extracting(RankedResult::artifactId)
                .containsExactly("test.junit.method:Cover");
        assertThat(appendix).extracting(RankedResult::artifactId).doesNotContain("java.method:Caller");
    }

    @Test
    void moduleArmDropsNeighbourInNonMatchingModule() {
        // The neighbour artifact's module is "root" (the fixture default). An active moduleFilter of a
        // DIFFERENT module drops it; the matching moduleFilter keeps it.
        GraphSnapshot snapshot = snapshot(
                link("java.class:Caller", "java.class:Seed", "calls", Confidence.EXACT));
        List<RankedResult> rows = seeds(seed("java.class:Seed", 0.9));

        List<RankedResult> dropped = reranker.expand(rows, rows, Set.of(), "other-module", snapshot, ON);
        assertThat(dropped).isEmpty();

        List<RankedResult> kept = reranker.expand(rows, rows, Set.of(), "root", snapshot, ON);
        assertThat(kept).extracting(RankedResult::artifactId).containsExactly("java.class:Caller");
    }

    @Test
    void inertArmEmptyKindsNullModulePassesAllKinds() {
        // Empty activeKinds + null module ⇒ the guard is inert (back-compat with the no-filter fixtures):
        // a mixed-kind neighbour set all passes.
        GraphSnapshot snapshot = snapshot(
                link("test.junit.method:Cover", "java.class:Seed", "tests", Confidence.EXACT),
                link("java.method:Caller", "java.class:Seed", "calls", Confidence.EXACT));
        List<RankedResult> rows = seeds(seed("java.class:Seed", 0.9));

        List<RankedResult> appendix = reranker.expand(rows, rows, Set.of(), null, snapshot, ON);

        assertThat(appendix).extracting(RankedResult::artifactId)
                .containsExactlyInAnyOrder("test.junit.method:Cover", "java.method:Caller");
    }

    // ─────────────────────────────────────────── fixtures ──

    /**
     * No-filter expand: the existing T009–T021 fixtures use seedRows==lexicalRows and an empty active
     * kind set / null module (the inert FR-002b path), so they assert the SAME behaviour the original
     * single-list {@code expand} did — the mechanism correction is back-compatible on the no-filter path.
     */
    private List<RankedResult> expand(List<RankedResult> rows, GraphSnapshot snapshot,
            RetrievalControls controls) {
        return reranker.expand(rows, rows, Set.of(), null, snapshot, controls);
    }

    private List<RankedResult> expand(GraphExpansionReranker r, List<RankedResult> rows,
            GraphSnapshot snapshot, RetrievalControls controls) {
        return r.expand(rows, rows, Set.of(), null, snapshot, controls);
    }

    private static List<RankedResult> seeds(RankedResult... rows) {
        return List.of(rows);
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

    private GraphSnapshot snapshot(Link... links) {
        Map<String, Artifact> artifacts = new LinkedHashMap<>();
        for (Link l : links) {
            artifacts.computeIfAbsent(l.sourceId(), GraphExpansionRerankerTest::artifact);
            artifacts.computeIfAbsent(l.targetId(), GraphExpansionRerankerTest::artifact);
        }
        return new GraphSnapshotStore().build("generation-1", "generation-1",
                new ArrayList<>(artifacts.values()), List.of(links));
    }

    private GraphSnapshot snapshotWith(List<Artifact> artifacts, List<Link> links) {
        return new GraphSnapshotStore().build("generation-1", "generation-1", artifacts, links);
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
