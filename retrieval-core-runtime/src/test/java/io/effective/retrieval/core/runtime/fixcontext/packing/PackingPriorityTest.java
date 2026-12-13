package io.effective.retrieval.core.runtime.fixcontext.packing;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 156 (T005 / FR-003/FR-004/G2-M2) — the pure integer-{@code long} priority scorer
 * {@code P = multiplicity * ((conf_bp * role_bp) / 10000)} with multiplicity OUTSIDE the lossy division so
 * the multiplicity signal is never swallowed (the G2-M2 trap that collapsed mult-1→0). The matrix MUST
 * DISTINGUISH every (multiplicity, confidence) pair and assert EXACT {@code long} values (no tolerance).
 * conf_bp is PINNED (FR-004): EXACT=MANUAL=10000, INFERRED=6000, HEURISTIC=3000, unknown→3000. Overflow is
 * asserted at the maxima; equal P → the caller falls back to the existing key (a strict total order, proven
 * by the first-fit group-selection helper test).
 */
class PackingPriorityTest {

    private static final PackingWeights NEUTRAL = PackingWeights.DEFAULT;

    private static long score(int mult, String band) {
        return PackingPriority.score(mult, band, PackingWeights.DEFAULT_ROLE_BP, NEUTRAL);
    }

    @Test
    void confBpIsPinnedAndClosedWithElseToLowest() {
        assertThat(PackingPriority.confBp("EXACT", NEUTRAL)).isEqualTo(10000);
        assertThat(PackingPriority.confBp("MANUAL", NEUTRAL)).isEqualTo(10000);
        assertThat(PackingPriority.confBp("INFERRED", NEUTRAL)).isEqualTo(6000);
        assertThat(PackingPriority.confBp("HEURISTIC", NEUTRAL)).isEqualTo(3000);
        // unknown / null → the lowest weight (3000), never a float, never 0.
        assertThat(PackingPriority.confBp("WHATEVER", NEUTRAL)).isEqualTo(3000);
        assertThat(PackingPriority.confBp(null, NEUTRAL)).isEqualTo(3000);
    }

    @Test
    void formulaDistinguishesEveryMultiplicityConfidencePair() {
        // mult-1 across bands: the base = (conf_bp * 10000)/10000 = conf_bp.
        assertThat(score(1, "EXACT")).isEqualTo(10000L);
        assertThat(score(1, "MANUAL")).isEqualTo(10000L);
        assertThat(score(1, "INFERRED")).isEqualTo(6000L);
        assertThat(score(1, "HEURISTIC")).isEqualTo(3000L);
        // multiplicity OUTSIDE the division (the G2-M2 fix): mult-N INFERRED = N * 6000.
        assertThat(score(2, "INFERRED")).isEqualTo(12000L);
        assertThat(score(3, "INFERRED")).isEqualTo(18000L);
        // every (mult, conf) pair is distinct: a mult-1 EXACT (10000) sits between mult-1 INFERRED (6000)
        // and mult-2 INFERRED (12000) — multiplicity is NOT swallowed.
        assertThat(score(1, "EXACT")).isGreaterThan(score(1, "INFERRED"));
        assertThat(score(2, "INFERRED")).isGreaterThan(score(1, "EXACT"));
    }

    @Test
    void roleBpMultipliesInsideTheBaseBeforeMultiplicity() {
        // role_bp 20000 (2.0×) under EXACT: base = (10000*20000)/10000 = 20000; mult-3 = 60000.
        assertThat(PackingPriority.score(1, "EXACT", 20000, NEUTRAL)).isEqualTo(20000L);
        assertThat(PackingPriority.score(3, "EXACT", 20000, NEUTRAL)).isEqualTo(60000L);
        // neutral role (10000) leaves the base == conf_bp.
        assertThat(PackingPriority.score(1, "EXACT", PackingWeights.DEFAULT_ROLE_BP, NEUTRAL)).isEqualTo(10000L);
    }

    @Test
    void integerTruncationHappensOnceInTheBaseNotPerMultiplicity() {
        // A role_bp of 3 under HEURISTIC: base = (3000*3)/10000 = 9000/10000 = 0 (integer truncation once);
        // mult-100 = 100 * 0 = 0 (NOT 100 * 0.9). Truncation is in the base, applied once, then scaled.
        assertThat(PackingPriority.score(100, "HEURISTIC", 3, NEUTRAL)).isEqualTo(0L);
        // role_bp 40000 under HEURISTIC: base = (3000*40000)/10000 = 12000; mult-2 = 24000.
        assertThat(PackingPriority.score(2, "HEURISTIC", 40000, NEUTRAL)).isEqualTo(24000L);
    }

    @Test
    void noOverflowAtTheMaxima() {
        // Worst case: max multiplicity (well under 10^6) × the base at max conf_bp × MAX_ROLE_BP.
        long base = (10000L * PackingWeights.MAX_ROLE_BP) / 10000L; // == MAX_ROLE_BP
        long maxMult = 1_000_000L;
        long expected = maxMult * base;
        assertThat(PackingPriority.score(1_000_000, "EXACT", PackingWeights.MAX_ROLE_BP, NEUTRAL))
                .isEqualTo(expected);
        // stays far below Long.MAX_VALUE (≈9.2e18): 10^6 × 10^5 = 10^11.
        assertThat(expected).isLessThan(Long.MAX_VALUE / 1000L);
        assertThat(expected).isPositive();
    }

    @Test
    void scoreBasisReflectsActiveSignals() {
        // single-group, neutral role, single band → "multiplicity" (the always-present primary signal).
        assertThat(PackingPriority.scoreBasis(false, false)).isEqualTo("multiplicity");
        // confidence varies across groups → "+confidence".
        assertThat(PackingPriority.scoreBasis(true, false)).isEqualTo("multiplicity+confidence");
        // a non-neutral role contributed → "+role".
        assertThat(PackingPriority.scoreBasis(false, true)).isEqualTo("multiplicity+role");
        assertThat(PackingPriority.scoreBasis(true, true)).isEqualTo("multiplicity+confidence+role");
    }

    // ===== first-fit whole-group selection (FR-002 step 3-5) =====

    /** A scored group fixture: a key, a priority P, the existing-key ordinal, and its edge ids. */
    private static PackingPriority.Group<String> group(long p, int keyOrdinal, String... edges) {
        return new PackingPriority.Group<>(p, keyOrdinal, List.of(edges));
    }

    @Test
    void firstFitStopsOnTheFirstOverflowingGroupNoBackfill() {
        // The PINNED case: G1(40), G2(15), G3(8) cap 50 → kept = {G1} (40), NOT {G1,G3} (no best-fit backfill).
        PackingPriority.Group<String> g1 = group(300, 0, edges(40, "g1"));
        PackingPriority.Group<String> g2 = group(200, 1, edges(15, "g2"));
        PackingPriority.Group<String> g3 = group(100, 2, edges(8, "g3"));
        PackingPriority.Selection<String> sel = PackingPriority.selectFirstFit(List.of(g1, g2, g3), 50);
        assertThat(sel.kept()).hasSize(40);
        assertThat(sel.kept()).allMatch(id -> id.startsWith("g1"));
        assertThat(sel.droppedGroupCount()).isEqualTo(2);
    }

    @Test
    void wholeGroupsAdmittedUntilTheNextWouldOverflow() {
        PackingPriority.Group<String> g1 = group(300, 0, edges(30, "g1"));
        PackingPriority.Group<String> g2 = group(200, 1, edges(15, "g2"));
        PackingPriority.Group<String> g3 = group(100, 2, edges(20, "g3"));
        // cap 50: G1(30)+G2(15)=45 ≤ 50; +G3(20)=65 > 50 → STOP. kept = {G1,G2} = 45.
        PackingPriority.Selection<String> sel = PackingPriority.selectFirstFit(List.of(g1, g2, g3), 50);
        assertThat(sel.kept()).hasSize(45);
        assertThat(sel.droppedGroupCount()).isEqualTo(1);
    }

    @Test
    void singleOverLargeGroupAdmittedAndEdgeTrimmedToCap() {
        // The highest-priority group alone exceeds the cap → admit it, trim its edges to cap (edge-prefix),
        // never return empty. The group reports its ORIGINAL size via the selection.
        PackingPriority.Group<String> big = group(900, 0, edges(70, "big"));
        PackingPriority.Group<String> small = group(100, 1, edges(5, "small"));
        PackingPriority.Selection<String> sel = PackingPriority.selectFirstFit(List.of(big, small), 50);
        assertThat(sel.kept()).hasSize(50);
        assertThat(sel.kept()).allMatch(id -> id.startsWith("big"));
        assertThat(sel.overLargeTrimmed()).isTrue();
    }

    @Test
    void nonTruncatingSelectionKeepsEveryEdge() {
        PackingPriority.Group<String> g1 = group(300, 0, edges(10, "g1"));
        PackingPriority.Group<String> g2 = group(200, 1, edges(5, "g2"));
        PackingPriority.Selection<String> sel = PackingPriority.selectFirstFit(List.of(g1, g2), 50);
        assertThat(sel.kept()).hasSize(15);
        assertThat(sel.droppedGroupCount()).isZero();
        assertThat(sel.overLargeTrimmed()).isFalse();
    }

    @Test
    void tieOnPriorityFallsBackToTheExistingKeyOrdinal() {
        // equal P → the lower keyOrdinal (the existing lexicographic key) is selected first; strict total order.
        PackingPriority.Group<String> later = group(500, 5, edges(30, "later"));
        PackingPriority.Group<String> earlier = group(500, 2, edges(30, "earlier"));
        PackingPriority.Selection<String> sel = PackingPriority.selectFirstFit(List.of(later, earlier), 50);
        // cap 50: only ONE 30-edge group fits; the earlier-ordinal group wins the tie.
        assertThat(sel.kept()).hasSize(30);
        assertThat(sel.kept()).allMatch(id -> id.startsWith("earlier"));
    }

    @Test
    void confidenceBandDominatesPrioritySoHeuristicNeverBeatsExact() {
        // FR-006: a high-multiplicity HEURISTIC group (bandRank 2, huge P) must NOT be selected over a
        // low-P EXACT group (bandRank 0). Band is the PRIMARY selection key.
        PackingPriority.Group<String> exact = new PackingPriority.Group<>(0, 10000, 0, List.of(edges(30, "exact")));
        PackingPriority.Group<String> heuristicBig =
                new PackingPriority.Group<>(2, 999999, 1, List.of(edges(30, "heur")));
        PackingPriority.Selection<String> sel =
                PackingPriority.selectFirstFit(List.of(heuristicBig, exact), 30);
        // cap 30: only ONE group fits; the EXACT group wins despite the HEURISTIC group's far larger P.
        assertThat(sel.kept()).hasSize(30);
        assertThat(sel.kept()).allMatch(id -> id.startsWith("exact"));
    }

    @Test
    void tripleTieBandThenPThenKeyResolvesDeterministicallyInExactOrder() {
        // Three groups colliding on the FIRST two selection keys (same bandRank 1, same P 12000) so the THIRD
        // key — the existing-key ordinal — is the SOLE discriminator. cap 30 admits exactly TWO 15-edge groups;
        // the ordinal order (2, 5, 9) decides which two: ordinal-2 then ordinal-5 are kept, ordinal-9 dropped.
        // Case 3 (band + P + id triple-tie, exact order).
        PackingPriority.Group<String> mid = new PackingPriority.Group<>(1, 12000, 5, List.of(edges(15, "mid")));
        PackingPriority.Group<String> first = new PackingPriority.Group<>(1, 12000, 2, List.of(edges(15, "first")));
        PackingPriority.Group<String> last = new PackingPriority.Group<>(1, 12000, 9, List.of(edges(15, "last")));
        // Insertion order is adversarial (last, mid, first) so the SORT must drive the result, not the input.
        PackingPriority.Selection<String> sel =
                PackingPriority.selectFirstFit(List.of(last, mid, first), 30);
        assertThat(sel.kept()).hasSize(30);
        // The two lowest-ordinal groups survive; the highest-ordinal group is the one dropped.
        assertThat(sel.kept()).anyMatch(id -> id.startsWith("first"));
        assertThat(sel.kept()).anyMatch(id -> id.startsWith("mid"));
        assertThat(sel.kept()).noneMatch(id -> id.startsWith("last"));
        // Exact membership pin: first's 15 edges then mid's 15 edges, each in their internal order.
        assertThat(sel.kept().subList(0, 15)).allMatch(id -> id.startsWith("first"));
        assertThat(sel.kept().subList(15, 30)).allMatch(id -> id.startsWith("mid"));
    }

    @Test
    void loneGroupOverCapIsAdmittedAndEdgeTrimmedAtTheUnitLevel() {
        // Case 7: a SINGLE group larger than the cap is admit-and-trimmed to the cap by the edge-prefix.
        // NOTE: this is the GENERIC selectFirstFit contract for any future un-deduped (multi-edge-group) source.
        // It is STRUCTURALLY UNREACHABLE through the fix-context read model today: the persisted store dedups
        // calls links per (source, target), so every fix-context selection group is exactly ONE Neighbor (one
        // cap slot) — a group can never exceed the cap (see ANALYSIS "Implementation notes"). We pin it at the
        // helper level (where it IS reachable) rather than fabricate an unreachable read-model path.
        PackingPriority.Group<String> lone = new PackingPriority.Group<>(0, 99999, 0, List.of(edges(73, "lone")));
        PackingPriority.Selection<String> sel = PackingPriority.selectFirstFit(List.of(lone), 50);
        assertThat(sel.kept()).hasSize(50);
        assertThat(sel.kept()).allMatch(id -> id.startsWith("lone"));
        assertThat(sel.overLargeTrimmed()).isTrue();
        // The edge-PREFIX is kept (the group's first 50 edges, in their existing internal order), not a suffix.
        assertThat(sel.kept().get(0)).isEqualTo("lone#0");
        assertThat(sel.kept().get(49)).isEqualTo("lone#49");
        // A non-empty input never returns empty.
        assertThat(sel.kept()).isNotEmpty();
    }

    private static String[] edges(int n, String prefix) {
        String[] out = new String[n];
        for (int i = 0; i < n; i++) {
            out[i] = prefix + "#" + i;
        }
        return out;
    }
}
