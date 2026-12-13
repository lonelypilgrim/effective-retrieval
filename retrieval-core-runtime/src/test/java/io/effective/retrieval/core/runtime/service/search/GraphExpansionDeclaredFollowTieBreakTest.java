package io.effective.retrieval.core.runtime.service.search;

import static org.assertj.core.api.Assertions.assertThat;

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

/**
 * Feature 528 (FR-001, FR-002, FR-006; US1 AS1-AS4, US2 AS1): at equal score and equal coupling degree, the served
 * default rule selects a candidate reached through a declared appendix follow before an undeclared one, at every
 * bounded selection: the per-seed quota, the budget fill, the global cap and 473's deferred offers. These are the
 * membership oracles; the served fixture checks the order end to end.
 *
 * <p>Every tie is built from seeds scored 1.0 and INFERRED links (1.0 × 0.85 = 0.85), each candidate linked to one
 * seed once (coupling 1) unless a test says otherwise. Undeclared callers carry {@code java.method:} ids and the
 * declared entries {@code zz.route:} ids, so the id order alone always puts the entry last: that is the pre-528 order
 * the {@code alphabetical} arm reproduces.
 */
class GraphExpansionDeclaredFollowTieBreakTest {

    private static final String HANDLED_BY = "acme.route.handled_by";
    private static final RetrievalControls ON = RetrievalControls.defaults().withGraphExpand(true);
    private static final TieBreakRule SERVED = TieBreakRules.resolve(TieBreakRules.DEFAULT_NAME);
    private static final TieBreakRule ALPHABETICAL = TieBreakRules.resolve(AlphabeticalTieBreak.NAME);
    private static final String TARGET = "java.method:com.acme.Target#get()";
    private static final String ENTRY = "zz.route:src/main/resources/routes.xml#get";

    private final GraphExpansionReranker reranker =
            new GraphExpansionReranker(new GraphTraversalService(), Set.of(HANDLED_BY));

    // ------------------------------------------------------------------------------------ quota

    @Test
    void theDeclaredEntryTakesThePerSeedQuotaSlotThatTheIdWouldGiveACaller() {
        Fixture f = new Fixture();
        f.seed(TARGET);
        for (int c = 0; c < GraphExpansionReranker.MAX_PER_SEED; c++) {
            f.link(caller("Tied", c), TARGET, "calls", Confidence.INFERRED);
        }
        f.link(ENTRY, TARGET, HANDLED_BY, Confidence.INFERRED);
        // Four more seeds, five EXACT callers each: 20 winners at 1.0, so with the target's 5 the quota yields exactly
        // MAX_INJECTED winners, the fill never runs, and a candidate cut by the quota is gone.
        f.exactSeeds(4, GraphExpansionReranker.MAX_PER_SEED);

        List<RankedResult> served = f.expand(SERVED);
        List<RankedResult> alphabetical = f.expand(ALPHABETICAL);

        assertThat(served).hasSize(GraphExpansionReranker.MAX_INJECTED);
        assertThat(ids(tiedAt(served, 0.85))).containsExactly(ENTRY,
                caller("Tied", 0), caller("Tied", 1), caller("Tied", 2), caller("Tied", 3));
        assertThat(ids(tiedAt(alphabetical, 0.85))).containsExactly(
                caller("Tied", 0), caller("Tied", 1), caller("Tied", 2), caller("Tied", 3), caller("Tied", 4));
    }

    // ------------------------------------------------------------------------------------- fill

    @Test
    void theFillTakesTheDeclaredEntryAmongTiedLeftovers() {
        Fixture f = new Fixture();
        f.seed(TARGET);
        // The target's quota goes to five EXACT callers at 1.0; the entry and one tied caller are leftovers at 0.85.
        for (int c = 0; c < GraphExpansionReranker.MAX_PER_SEED; c++) {
            f.link(caller("Exact", c), TARGET, "calls", Confidence.EXACT);
        }
        f.link(caller("Leftover", 0), TARGET, "calls", Confidence.INFERRED);
        f.link(ENTRY, TARGET, HANDLED_BY, Confidence.INFERRED);
        // 19 more EXACT winners: 24 after the quota, so the fill has exactly one slot.
        f.exactSeeds(3, GraphExpansionReranker.MAX_PER_SEED);
        f.exactSeeds(1, GraphExpansionReranker.MAX_PER_SEED - 1, "Last");

        List<RankedResult> served = f.expand(SERVED);
        List<RankedResult> alphabetical = f.expand(ALPHABETICAL);

        assertThat(served).hasSize(GraphExpansionReranker.MAX_INJECTED);
        assertThat(ids(tiedAt(served, 0.85))).containsExactly(ENTRY);
        assertThat(ids(tiedAt(alphabetical, 0.85))).containsExactly(caller("Leftover", 0));
    }

    // -------------------------------------------------------------------------------------- cap

    @Test
    void theDeclaredEntrySurvivesTheGlobalCapAndLeadsTheTiedBlock() {
        Fixture f = new Fixture();
        // Six seeds, five tied candidates each: 30 quota winners at 0.85 for 25 slots. The target's five are four
        // callers and the entry, so the quota keeps the entry under either rule and only the cap can drop it.
        f.seed(TARGET);
        for (int c = 0; c < GraphExpansionReranker.MAX_PER_SEED - 1; c++) {
            f.link(caller("Target", c), TARGET, "calls", Confidence.INFERRED);
        }
        f.link(ENTRY, TARGET, HANDLED_BY, Confidence.INFERRED);
        for (int s = 0; s < 5; s++) {
            String seed = "java.method:com.acme.Other" + s + "#get()";
            f.seed(seed);
            for (int c = 0; c < GraphExpansionReranker.MAX_PER_SEED; c++) {
                f.link(caller("Other" + s + "_", c), seed, "calls", Confidence.INFERRED);
            }
        }

        List<RankedResult> served = f.expand(SERVED);
        List<RankedResult> alphabetical = f.expand(ALPHABETICAL);

        assertThat(served).hasSize(GraphExpansionReranker.MAX_INJECTED);
        assertThat(served).extracting(RankedResult::score).containsOnly(0.85);
        assertThat(served.get(0).artifactId()).isEqualTo(ENTRY);
        assertThat(alphabetical).hasSize(GraphExpansionReranker.MAX_INJECTED);
        assertThat(ids(alphabetical)).doesNotContain(ENTRY);
    }

    // ------------------------------------------------------------------------- what decides first

    @Test
    void aMoreCoupledCallerStillPrecedesTheDeclaredEntry() {
        Fixture f = new Fixture();
        String second = "java.method:com.acme.Second#get()";
        f.seed(TARGET);
        f.seed(second);
        // The caller reaches both seeds (coupling 2), and its id sorts after the entry's ("zzz." > "zz.route:"), so
        // only the coupling step can order it first; a declared step placed ahead of coupling would put the entry first.
        String twice = "zzz.caller:com.acme.Twice#run()";
        f.link(twice, TARGET, "calls", Confidence.INFERRED);
        f.link(twice, second, "calls", Confidence.INFERRED);
        f.link(ENTRY, TARGET, HANDLED_BY, Confidence.INFERRED);

        List<RankedResult> served = f.expand(SERVED);

        assertThat(served).extracting(RankedResult::score).containsOnly(0.85);
        assertThat(ids(served)).containsExactly(twice, ENTRY);
    }

    @Test
    void aHigherScoredCallerPrecedesTheDeclaredEntry() {
        Fixture f = new Fixture();
        f.seed(TARGET);
        String exact = "zzz.caller:com.acme.Exact#run()";
        f.link(exact, TARGET, "calls", Confidence.EXACT);
        f.link(ENTRY, TARGET, HANDLED_BY, Confidence.INFERRED);

        List<RankedResult> served = f.expand(SERVED);

        assertThat(ids(served)).containsExactly(exact, ENTRY);
        assertThat(served).extracting(RankedResult::score).containsExactly(1.0, 0.85);
    }

    @Test
    void twoDeclaredEntriesAtAFullTieOrderByIdAheadOfATiedCaller() {
        Fixture f = new Fixture();
        f.seed(TARGET);
        String entryB = "zz.route:src/main/resources/routes.xml#get-b";
        f.link(caller("Tied", 0), TARGET, "calls", Confidence.INFERRED);
        f.link(entryB, TARGET, HANDLED_BY, Confidence.INFERRED);
        f.link(ENTRY, TARGET, HANDLED_BY, Confidence.INFERRED);

        List<RankedResult> served = f.expand(SERVED);

        assertThat(ids(served)).containsExactly(ENTRY, entryB, caller("Tied", 0));
        assertThat(served).extracting(RankedResult::score).containsOnly(0.85);
    }

    // -------------------------------------------------------------------------------- deferred

    @Test
    void aDeferredDeclaredEntryLeadsTheTiedBlockOfTheWindowedAppendix() {
        Fixture f = new Fixture();
        f.seed(TARGET);
        f.link(caller("Tied", 0), TARGET, "calls", Confidence.INFERRED);
        f.link(ENTRY, TARGET, HANDLED_BY, Confidence.INFERRED);
        // The entry is also a lexical row below the protected window, so it is deferred (473).
        List<RankedResult> lexical = new ArrayList<>(f.seeds);
        lexical.add(seed(ENTRY, 0.4));
        Set<String> protectedIds = Set.of(TARGET);

        GraphExpansionReranker.Windowed served = reranker.expandWindowed(f.seeds, lexical, protectedIds, Set.of(),
                null, f.snapshot(), ON, List.of(), SERVED);
        GraphExpansionReranker.Windowed alphabetical = reranker.expandWindowed(f.seeds, lexical, protectedIds,
                Set.of(), null, f.snapshot(), ON, List.of(), ALPHABETICAL);

        assertThat(ids(served.control().rows())).containsExactly(caller("Tied", 0));
        assertThat(ids(served.windowed().rows())).containsExactly(ENTRY, caller("Tied", 0));
        assertThat(ids(alphabetical.windowed().rows())).containsExactly(caller("Tied", 0), ENTRY);
    }

    // ------------------------------------------------------------------------------ provenance

    @Test
    void theDeclaredStatusComesFromTheLinkNotFromTheNeighboursKind() {
        Fixture f = new Fixture();
        f.seed(TARGET);
        // A neighbour of the route kind reached through `calls` is not a declared follow; the one reached through the
        // declared type is, although its id sorts after the first.
        String routeByCalls = "zz.route:src/main/resources/routes.xml#aaa";
        f.link(routeByCalls, TARGET, "calls", Confidence.INFERRED);
        f.link(ENTRY, TARGET, HANDLED_BY, Confidence.INFERRED);

        List<RankedResult> served = f.expand(SERVED);

        assertThat(ids(served)).containsExactly(ENTRY, routeByCalls);
        assertThat(served).extracting(RankedResult::explanation).containsExactly(
                "graph-expanded from " + TARGET + " via " + HANDLED_BY + " (INFERRED)",
                "graph-expanded from " + TARGET + " via calls (INFERRED)");
    }

    @Test
    void theMergeKeepsTheLowerSeedsProvenanceSoTheDeclaredBitFollowsIt() {
        // One neighbour reached at the same score from two seeds, once through `calls` and once through the declared
        // follow. The merge (D6, unchanged) keeps the provenance of the seed whose id sorts first, and the declared bit
        // travels with it. A tied caller with the same coupling (2) makes the bit decide the order.
        String a = "java.method:com.acme.A#get()";
        String b = "java.method:com.acme.B#get()";
        String twice = caller("Twice", 0);

        Fixture undeclaredWins = new Fixture();
        undeclaredWins.seed(a);
        undeclaredWins.seed(b);
        undeclaredWins.link(ENTRY, a, "calls", Confidence.INFERRED);
        undeclaredWins.link(ENTRY, b, HANDLED_BY, Confidence.INFERRED);
        undeclaredWins.link(twice, a, "calls", Confidence.INFERRED);
        undeclaredWins.link(twice, b, "calls", Confidence.INFERRED);

        Fixture declaredWins = new Fixture();
        declaredWins.seed(a);
        declaredWins.seed(b);
        declaredWins.link(ENTRY, a, HANDLED_BY, Confidence.INFERRED);
        declaredWins.link(ENTRY, b, "calls", Confidence.INFERRED);
        declaredWins.link(twice, a, "calls", Confidence.INFERRED);
        declaredWins.link(twice, b, "calls", Confidence.INFERRED);

        List<RankedResult> lowerSeedUndeclared = undeclaredWins.expand(SERVED);
        List<RankedResult> lowerSeedDeclared = declaredWins.expand(SERVED);

        assertThat(lowerSeedUndeclared).extracting(RankedResult::score).containsOnly(0.85);
        assertThat(ids(lowerSeedUndeclared)).containsExactly(twice, ENTRY);
        assertThat(lowerSeedUndeclared.get(1).explanation())
                .isEqualTo("graph-expanded from " + a + " via calls (INFERRED)");
        assertThat(lowerSeedDeclared).extracting(RankedResult::score).containsOnly(0.85);
        assertThat(ids(lowerSeedDeclared)).containsExactly(ENTRY, twice);
        assertThat(lowerSeedDeclared.get(0).explanation())
                .isEqualTo("graph-expanded from " + a + " via " + HANDLED_BY + " (INFERRED)");
    }

    // ------------------------------------------------------------------------------ degeneracy

    @Test
    void withNoDeclaredCandidateTheServedOrderIsScoreThenCouplingThenId() {
        Fixture f = new Fixture();
        String second = "java.method:com.acme.Second#get()";
        f.seed(TARGET);
        f.seed(second);
        f.link(caller("A", 0), TARGET, "calls", Confidence.INFERRED);
        f.link("java.class:com.acme.Wired", TARGET, "injects", Confidence.INFERRED);
        f.link("java.class:com.acme.TargetTest", TARGET, "tests", Confidence.HEURISTIC);
        f.link("java.method:com.acme.Zed#run()", TARGET, "calls", Confidence.EXACT);
        f.link("java.method:com.acme.Zz#run()", TARGET, "calls", Confidence.INFERRED);
        f.link("java.method:com.acme.Zz#run()", second, "calls", Confidence.INFERRED);

        List<RankedResult> served = f.expand(SERVED);

        assertThat(ids(served)).containsExactly(
                "java.method:com.acme.Zed#run()",
                "java.method:com.acme.Zz#run()",
                "java.class:com.acme.Wired",
                caller("A", 0),
                "java.class:com.acme.TargetTest");
        assertThat(served).extracting(RankedResult::score).containsExactly(1.0, 0.85, 0.85, 0.85, 0.55);
    }

    // ---------------------------------------------------------------------------------- helpers

    private static String caller(String group, int index) {
        return "java.method:com.acme.Caller" + group + index + "#run()";
    }

    private static List<RankedResult> tiedAt(List<RankedResult> rows, double score) {
        return rows.stream().filter(r -> r.score() == score).toList();
    }

    private static List<String> ids(List<RankedResult> rows) {
        return rows.stream().map(RankedResult::artifactId).toList();
    }

    private static RankedResult seed(String artifactId, double score) {
        return new RankedResult(artifactId, artifactId, artifactId, "", MatchPhase.EXACT, 1, score,
                List.of("id"), "src/Seed.java", true, "seed", Confidence.EXACT, List.of(),
                artifactId.substring(0, artifactId.indexOf(':')), "root", null, null, null);
    }

    /** A synthetic snapshot built from links, with its seeds in lexical order. */
    private final class Fixture {
        private final List<RankedResult> seeds = new ArrayList<>();
        private final List<Link> links = new ArrayList<>();

        void seed(String id) {
            seeds.add(GraphExpansionDeclaredFollowTieBreakTest.seed(id, 1.0));
        }

        void link(String source, String target, String type, Confidence confidence) {
            Evidence evidence = new Evidence("test", "src/main/resources/routes.xml", 3, 3, source + " -> " + target,
                    "fixture", confidence);
            links.add(new Link(source + "|" + type + "|" + target, source, target, type, confidence, "fixture",
                    Map.of(), "test", "generation-1", List.of(evidence)));
        }

        void exactSeeds(int count, int callersEach) {
            exactSeeds(count, callersEach, "Exact");
        }

        void exactSeeds(int count, int callersEach, String group) {
            for (int s = 0; s < count; s++) {
                String seed = "java.method:com.acme." + group + "Seed" + s + "#get()";
                seed(seed);
                for (int c = 0; c < callersEach; c++) {
                    link(caller(group + "Seed" + s + "_", c), seed, "calls", Confidence.EXACT);
                }
            }
        }

        GraphSnapshot snapshot() {
            Map<String, Artifact> artifacts = new LinkedHashMap<>();
            for (RankedResult s : seeds) {
                artifacts.computeIfAbsent(s.artifactId(), GraphExpansionDeclaredFollowTieBreakTest::artifact);
            }
            for (Link l : links) {
                artifacts.computeIfAbsent(l.sourceId(), GraphExpansionDeclaredFollowTieBreakTest::artifact);
                artifacts.computeIfAbsent(l.targetId(), GraphExpansionDeclaredFollowTieBreakTest::artifact);
            }
            return new GraphSnapshotStore().build("generation-1", "generation-1", new ArrayList<>(artifacts.values()),
                    links);
        }

        List<RankedResult> expand(TieBreakRule rule) {
            return reranker.expandWithProvenance(seeds, seeds, Set.of(), null, snapshot(), ON, List.of(), rule).rows();
        }
    }

    private static Artifact artifact(String id) {
        String kind = id.substring(0, id.indexOf(':'));
        String name = id.substring(id.indexOf(':') + 1);
        String path = kind.equals("zz.route") ? "src/main/resources/routes.xml" : "src/main/java/Fixture.java";
        return new Artifact(id, kind, "root", name, name, "summary", "", path, Map.of(), "test", "generation-1",
                List.of(new Evidence("test", path, 1, 1, id, "fixture", Confidence.EXACT)));
    }
}
