package io.effective.retrieval.core.runtime.context;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 340 (ROADMAP #171) — the gate. Runs on every {@code verify} and writes nothing.
 *
 * <p>Each sabotage arm is asserted from the <b>moved id-lists</b>, never from the derived
 * {@code verdict} field: asserting {@code verdict == RED} would be trusting the thing under test.
 * Every arm below was observed RED against the real assembler before these assertions were written.
 */
class MetamorphicRankingMeasureTest {

    private static final List<String> SEEDS_AB =
            List.of(MetamorphicFixtures.SEED_A, MetamorphicFixtures.SEED_B);
    private static final List<String> SEEDS_BA =
            List.of(MetamorphicFixtures.SEED_B, MetamorphicFixtures.SEED_A);

    /** The shared baseline fixture: exact match admitted, noise rejected. */
    private static GraphSnapshot baselineGraph() {
        return MetamorphicFixtures.capBindingGraph(
                MetamorphicFixtures.EXACT_MATCH_ADMITTED, MetamorphicFixtures.NOISE_REJECTED);
    }

    // ── clause (i): the cap must actually bind, or every relation below is vacuous ──────────────

    @Test
    void theCapBindsOnTheSharedFixtureAndTheCapSetStaysUnderTheClampCeiling() {
        List<String> capSet = MetamorphicMeasure.capSet(baselineGraph(), SEEDS_AB);
        long nonSeed = capSet.stream().filter(id -> !SEEDS_AB.contains(id)).count();

        // 16 eligible java.method neighbours (8 + 8) plus two injections, for a cap of 12.
        assertThat(nonSeed).isEqualTo(12);
        assertThat(capSet).hasSize(14);
        // The clamp ceiling is what makes the cap-set observable at all: at or above it the head
        // cut would rebind and the "cap-set" reading would silently become a truncated head. The
        // recipe is only valid while the fixture stays under the production clamp, so assert
        // against the production value rather than restating the size pinned two lines above.
        assertThat(MetamorphicMeasure.CAPSET_MAX_ARTIFACTS)
                .as("the observation recipe must not exceed RelatedContextRequest's clamp")
                .isEqualTo(RelatedContextRequest.builder("x").maxArtifacts(10_000).build().maxArtifacts());
    }

    @Test
    void flippabilityInputsAreCountedFromTheGraph() {
        // These three reach the published artifact and nothing else asserts them; replacing any of
        // them with a constant used to leave the whole suite green.
        GraphSnapshot graph = baselineGraph();

        // 8 + 8 disjoint callees plus the two injections, all java.method.
        assertThat(MetamorphicMeasure.eligibleNeighbourCount(graph, SEEDS_AB)).isEqualTo(18);
        assertThat(MetamorphicMeasure.contendingSeedCount(graph, SEEDS_AB)).isEqualTo(2);
        assertThat(MetamorphicMeasure.neighbourSetsDistinct(graph, SEEDS_AB)).isTrue();
        assertThat(MetamorphicMeasure.neighboursOf(graph, MetamorphicFixtures.SEED_A)).hasSize(8);

        // A one-seed graph cannot contend, and its neighbour sets cannot differ.
        assertThat(MetamorphicMeasure.neighbourSetsDistinct(graph, List.of(MetamorphicFixtures.SEED_A)))
                .isFalse();
        assertThat(MetamorphicMeasure.contendingSeedCount(graph, List.of(MetamorphicFixtures.SEED_A)))
                .isEqualTo(1);
    }

    @Test
    void conservationDetectsAViolation() {
        // The producing method had no failing-input test: gutting it to always-true left the suite
        // green, so FR-016 would have reported "respected" forever.
        List<String> overCap = new java.util.ArrayList<>();
        for (int i = 0; i < 13; i++) {
            overCap.add("java.method:a.over" + i + "#m()");
        }
        assertThat(MetamorphicMeasure.conservation(overCap, List.of(), SEEDS_AB).perKindCapRespected())
                .isFalse();

        // A non-seed ahead of a seed breaks the structural floor.
        List<String> badHead = List.of("java.method:a.a10#m()", MetamorphicFixtures.SEED_A);
        assertThat(MetamorphicMeasure.conservation(List.of(), badHead, SEEDS_AB).seedsPrecedeNonSeeds())
                .isFalse();

        // And a head longer than the binding cut.
        List<String> longHead = new java.util.ArrayList<>();
        for (int i = 0; i < MetamorphicMeasure.HEAD_MAX_ARTIFACTS + 1; i++) {
            longHead.add("java.method:a.h" + i + "#m()");
        }
        assertThat(MetamorphicMeasure.conservation(List.of(), longHead, SEEDS_AB)
                .headWithinMaxArtifacts()).isFalse();
    }

    @Test
    void seedPermutationKeepsTheCanonicalCapSet() {
        GraphSnapshot graph = baselineGraph();
        List<String> capSetAb = MetamorphicMeasure.capSet(graph, SEEDS_AB);
        List<String> capSetBa = MetamorphicMeasure.capSet(graph, SEEDS_BA);

        // Feature 410 applies the first-layer quota in canonical origin order.
        assertThat(capSetAb).containsExactlyElementsOf(capSetBa)
                .contains("java.method:a.a17#m()").doesNotContain("java.method:a.b17#m()");
        assertThat(capSetAb).hasSize(14);
    }

    // ── T010b — admitNoiseFirst ────────────────────────────────────────────────────────────────

    @Test
    void noiseIsRejectedAtBaseline_andAdmitNoiseFirstSabotageAdmitsIt() {
        List<String> baseline = MetamorphicMeasure.capSet(baselineGraph(), SEEDS_AB);
        assertThat(baseline).doesNotContain(MetamorphicFixtures.NOISE_REJECTED);

        GraphSnapshot sabotaged = MetamorphicFixtures.capBindingGraph(
                MetamorphicFixtures.EXACT_MATCH_ADMITTED, MetamorphicFixtures.NOISE_ADMITTED_FIRST);

        // RED: the injected id moves from rejected to admitted.
        assertThat(MetamorphicMeasure.capSet(sabotaged, SEEDS_AB))
                .contains(MetamorphicFixtures.NOISE_ADMITTED_FIRST);
    }

    // ── T010c — delayExactMatch ────────────────────────────────────────────────────────────────

    @Test
    void exactMatchIsInTheHeadAtBaseline_andDelayExactMatchSabotageEvictsIt() {
        // Predicate (a) is HEAD membership, not cap-set membership (plan D-MONO-HEAD).
        List<String> baselineHead = MetamorphicMeasure.head(baselineGraph(), SEEDS_AB);
        assertThat(baselineHead).contains(MetamorphicFixtures.EXACT_MATCH_ADMITTED);

        GraphSnapshot sabotaged = MetamorphicFixtures.capBindingGraph(
                MetamorphicFixtures.EXACT_MATCH_DELAYED, MetamorphicFixtures.NOISE_REJECTED);

        // RED: (a) flips true -> false, in the head AND in the cap-set.
        assertThat(MetamorphicMeasure.head(sabotaged, SEEDS_AB))
                .doesNotContain(MetamorphicFixtures.EXACT_MATCH_DELAYED);
        assertThat(MetamorphicMeasure.capSet(sabotaged, SEEDS_AB))
                .doesNotContain(MetamorphicFixtures.EXACT_MATCH_DELAYED);
    }

    // ── T010d — dropIdTiebreak (by-construction relation) ──────────────────────────────────────

    @Test
    void scorerPermuteIsByConstruction_andDropIdTiebreakSabotageChangesTheOrder() {
        RelatedContextCandidate zzz = new RelatedContextCandidate(
                MetamorphicFixtures.artifact("java.method:a.zzz", "java.method"), false, 1);
        RelatedContextCandidate aaa = new RelatedContextCandidate(
                MetamorphicFixtures.artifact("java.method:a.aaa", "java.method"), false, 1);
        RelatedContextScorer scorer = new RelatedContextScorer();

        // Identical kind and hop, no path strength: they tie on score AND minHop, so only the
        // artifactId leg separates them. Without that tie dropIdTiebreak would be a no-op.
        List<String> forward = ids(scorer.rank(List.of(zzz, aaa), RelatedIntent.UNDERSTAND, 0));
        List<String> reversed = ids(scorer.rank(List.of(aaa, zzz), RelatedIntent.UNDERSTAND, 0));
        assertThat(forward).containsExactly("java.method:a.aaa", "java.method:a.zzz");
        assertThat(forward).isEqualTo(reversed); // by construction: the comparator is a total order

        // RED: a comparator without the artifactId leg no longer separates them, so input order
        // survives and the two permutations disagree.
        List<RelatedContextCandidate> a = new ArrayList<>(List.of(zzz, aaa));
        List<RelatedContextCandidate> b = new ArrayList<>(List.of(aaa, zzz));
        a.sort(withoutIdTiebreak());
        b.sort(withoutIdTiebreak());
        // Exact, not a lone negative: without the id leg the sort is stable on equal keys, so each
        // permutation keeps its input order and the two disagree.
        assertThat(ids(a)).containsExactly("java.method:a.zzz", "java.method:a.aaa");
        assertThat(ids(b)).containsExactly("java.method:a.aaa", "java.method:a.zzz");
    }

    /** The shipped comparator minus its final {@code artifactId} leg. */
    static java.util.Comparator<RelatedContextCandidate> withoutIdTiebreak() {
        return java.util.Comparator
                .comparing((RelatedContextCandidate c) -> c.isSeed() ? 0 : 1)
                .thenComparing(java.util.Comparator.comparingLong(RelatedContextCandidate::score).reversed())
                .thenComparingInt(RelatedContextCandidate::minHop);
    }

    // ── T011 — FR-016 conservation, asserted on every baseline ─────────────────────────────────

    @Test
    void conservationChecksHoldOnTheBaseline() {
        GraphSnapshot graph = baselineGraph();
        List<String> capSet = MetamorphicMeasure.capSet(graph, SEEDS_AB);
        List<String> head = MetamorphicMeasure.head(graph, SEEDS_AB);

        MetamorphicMeasure.Conservation conservation =
                MetamorphicMeasure.conservation(capSet, head, SEEDS_AB);

        assertThat(conservation.perKindCapRespected()).isTrue();
        assertThat(conservation.headWithinMaxArtifacts()).isTrue();
        assertThat(conservation.seedsPrecedeNonSeeds()).isTrue();
        // The seed floor is structural: both seeds occupy the first two head slots.
        assertThat(head.subList(0, 2))
                .containsExactly(MetamorphicFixtures.SEED_A, MetamorphicFixtures.SEED_B);
    }

    private static List<String> ids(List<RelatedContextCandidate> candidates) {
        List<String> out = new ArrayList<>();
        for (RelatedContextCandidate c : candidates) {
            out.add(c.artifactId());
        }
        return out;
    }
}
