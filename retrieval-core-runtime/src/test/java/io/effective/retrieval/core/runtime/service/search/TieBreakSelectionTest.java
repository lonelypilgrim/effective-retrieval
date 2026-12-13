package io.effective.retrieval.core.runtime.service.search;

import static io.effective.retrieval.core.runtime.service.search.TieBreakFixtures.ON;
import static io.effective.retrieval.core.runtime.service.search.TieBreakFixtures.link;
import static io.effective.retrieval.core.runtime.service.search.TieBreakFixtures.seed;
import static io.effective.retrieval.core.runtime.service.search.TieBreakFixtures.snapshot;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 311 — oracles **O1** (exact ordered lists where the two rules' sets differ), **O5**
 * (membership equality when nothing is truncated), **O12** (the quota-collapse characterisation) and
 * the FR-006 score-invariance check.
 *
 * <p>Every assertion here is a full expected ordered list. Spec TQ-003 and RC-005.1 forbid
 * "the high-coupling row appears somewhere" — a containment assertion cannot distinguish a rule that
 * ordered correctly from one that merely failed to drop the row.
 */
class TieBreakSelectionTest {

    private final GraphExpansionReranker reranker = new GraphExpansionReranker(new GraphTraversalService());
    private final TieBreakRule coupling = new SubjectCouplingTieBreak();
    private final TieBreakRule alphabetical = new AlphabeticalTieBreak();

    // ------------------------------------------------------------------------------ O1 / SC-003

    @Test
    @DisplayName("O1: with the cap binding on ONE seed the rules return different sets; across seeds, the same set in a different ORDER")
    void theTwoRulesSelectDifferentSetsAtTheGlobalCap() {
        // A miniature of moat-06: one subject, many equally-scoring callers, a cap that binds.
        // Six seeds so the per-seed quota (5) never binds; the GLOBAL cap (25) does.
        // 30 low-coupling callers named so they sort BEFORE the high-coupling ones, plus 3 callers
        // that reach five seeds each. Under coupling the three coupled callers LEAD; under
        // alphabetical they trail. Membership coincides here — see the assertions — because the
        // coupled callers enter through seeds 1-5's OWN allocations, which no ordering of seed 0's
        // callers can prevent. The disjoint-membership claim belongs to the single-seed fixture
        // below.
        List<Link> links = new ArrayList<>();
        List<RankedResult> seeds = new ArrayList<>();
        for (int s = 0; s < 6; s++) {
            seeds.add(seed("java.class:S" + s, 1.0));
        }
        for (int i = 0; i < 30; i++) {
            // one edge each, to seed 0 — degree 1
            links.add(link("java.class:aLow" + String.format("%02d", i), "java.class:S0", "calls"));
        }
        for (int c = 0; c < 3; c++) {
            for (int s = 1; s <= 5; s++) {
                links.add(link("java.class:zHigh" + c, "java.class:S" + s, "calls"));
            }
        }

        List<String> byCoupling = ids(expand(coupling, seeds, snapshot(links.toArray(new Link[0]))));
        List<String> byAlpha = ids(expand(alphabetical, seeds, snapshot(links.toArray(new Link[0]))));

        // Feature 319: seed 0's twenty-five leftovers are no longer discarded — the budget fill returns
        // the spare global-cap slots to it, so the page is FULL (25) instead of eight. That is the
        // point of this fixture rather than a distortion of it: it is a miniature of moat-06, whose
        // real complaint was that twenty-five of 344 equal-scoring callers were shown while the rest of
        // the page sat empty.
        //
        // The rules still differ where feature 311 says they must: under coupling the three degree-5
        // callers LEAD. They do not fall off under alphabetical — an earlier version of this comment
        // said they did, and the assertions below refute it.
        assertThat(byCoupling).hasSize(GraphExpansionReranker.MAX_INJECTED);
        assertThat(byAlpha).hasSize(GraphExpansionReranker.MAX_INJECTED);
        assertThat(byCoupling.subList(0, 3)).containsExactly(
                "java.class:zHigh0", "java.class:zHigh1", "java.class:zHigh2");
        // SC-003, and the original conclusion of this fixture, unchanged: the ORDER differs while the
        // membership coincides. I first asserted here that alphabetical drops the coupled callers
        // entirely, and the test said otherwise — they enter through seeds 1-5's own quota
        // allocations, not through seed 0's ranking, so no ordering of seed 0's callers can exclude
        // them. The disjoint-membership claim is made by
        // theCoupledCallerDisplacesAnAlphabeticallyEarlierOneUnderTheCap, where a single seed makes
        // the two rules compete over the same list.
        assertThat(byCoupling).isNotEqualTo(byAlpha);
        assertThat(byCoupling).containsExactlyInAnyOrderElementsOf(byAlpha);
    }

    @Test
    @DisplayName("O1/SC-003: with the cap binding, the returned SETS differ by at least one member")
    void theCoupledCallerDisplacesAnAlphabeticallyEarlierOneUnderTheCap() {
        // One seed and a contested GLOBAL CAP. Feature 319 enlarged this from six callers to
        // twenty-six: with the budget fill returning spare capacity, six callers against a cap of
        // twenty-five means nothing is excluded and the two rules would return the same set — the
        // assertion would keep passing while no longer showing the disjointness it exists for.
        // Twenty-five alphabetically-early degree-1 callers plus one alphabetically-LAST caller with
        // degree 3 keeps exactly one candidate out, and the two rules keep out different ones.
        List<Link> links = new ArrayList<>();
        for (int i = 0; i < 25; i++) {
            links.add(link(String.format("java.class:a%02d", i), "java.class:S", "calls"));
        }
        links.add(link("java.class:zDeep", "java.class:S", "calls"));
        links.add(link("java.class:zDeep", "java.class:S", "injects"));
        links.add(link("java.class:zDeep", "java.class:S", "tests"));
        GraphSnapshot snapshot = snapshot(links.toArray(new Link[0]));

        List<String> byCoupling = ids(expand(coupling, List.of(seed("java.class:S", 1.0)), snapshot));
        List<String> byAlpha = ids(expand(alphabetical, List.of(seed("java.class:S", 1.0)), snapshot));

        assertThat(byCoupling).hasSize(GraphExpansionReranker.MAX_INJECTED);
        assertThat(byAlpha).hasSize(GraphExpansionReranker.MAX_INJECTED);
        // The sets are disjoint in exactly one member, which is what containment cannot show.
        assertThat(byCoupling).contains("java.class:zDeep").doesNotContain("java.class:a24");
        assertThat(byAlpha).contains("java.class:a24").doesNotContain("java.class:zDeep");
    }

    // ------------------------------------------------------- DEFAULT_RULE, and what it does NOT prove

    @Test
    @DisplayName("the legacy no-rule overload runs AlphabeticalTieBreak — NOT an FR-009 oracle")
    void theLegacyOverloadDefaultsToAlphabetical() {
        // WHAT THIS ASSERTS: the 7-arg `expandWithProvenance` delegates to the 8-arg one with
        // DEFAULT_RULE, and DEFAULT_RULE is an AlphabeticalTieBreak. That is a wiring fact, worth one
        // test.
        //
        // WHAT IT DOES NOT ASSERT, stated here because an earlier version of this test claimed it did
        // and the mandatory final review was right to call it out: this is NOT the FR-009 oracle. Both
        // sides run the SAME post-311 two-pass code with equivalent stateless comparators, so the
        // equality holds for any deterministic implementation of the 8-arg method. Revert the two-pass
        // change, break the coupling count, move a D0 predicate — both sides break identically and
        // this test stays green.
        //
        // FR-009's real discharge is the feature 280/293/299/309 reranker suites, which this feature
        // does not touch: they assert literal PRE-feature expected row lists, orders and rank integers
        // against the 7-arg path, so they go red if pass 1 perturbs anything. See evidence § 8.
        GraphSnapshot snapshot = snapshot(
                link("java.class:a1", "java.class:S", "calls"),
                link("java.class:zDeep", "java.class:S", "calls"),
                link("java.class:zDeep", "java.class:S", "injects"));
        List<RankedResult> seeds = List.of(seed("java.class:S", 1.0));

        List<RankedResult> legacy = reranker
                .expandWithProvenance(seeds, seeds, Set.of(), null, snapshot, ON, List.of())
                .rows();

        assertThat(ids(legacy)).containsExactly("java.class:a1", "java.class:zDeep");
        assertThat(ids(legacy)).isEqualTo(ids(expand(alphabetical, seeds, snapshot)));
        // and the OTHER rule differs on this fixture, so the default is a real choice, not the only
        // behaviour available.
        assertThat(ids(expand(coupling, seeds, snapshot)))
                .containsExactly("java.class:zDeep", "java.class:a1");
    }

    // ------------------------------------------------------------------------------------- O5

    @Test
    @DisplayName("O5: when nothing is truncated, membership is equal — order may legitimately differ")
    void anUntruncatedAppendixHasEqualMembershipUnderBothRules() {
        // Three callers, one seed: neither MAX_PER_SEED (5) nor MAX_INJECTED (25) binds, so no
        // candidate can be excluded and the rule cannot change WHICH rows come back.
        GraphSnapshot snapshot = snapshot(
                link("java.class:aaa", "java.class:S", "calls"),
                link("java.class:bbb", "java.class:S", "calls"),
                link("java.class:zzz", "java.class:S", "calls"),
                link("java.class:zzz", "java.class:S", "injects"));

        List<String> byCoupling = ids(expand(coupling, List.of(seed("java.class:S", 1.0)), snapshot));
        List<String> byAlpha = ids(expand(alphabetical, List.of(seed("java.class:S", 1.0)), snapshot));

        // Membership equal — the precision claim.
        assertThat(byCoupling).containsExactlyInAnyOrderElementsOf(byAlpha);
        // Order deliberately NOT asserted equal: on a plateau the shipped rule reorders an untruncated
        // appendix, and demanding identical order here would false-fail a correct implementation.
        assertThat(byCoupling).containsExactly("java.class:zzz", "java.class:aaa", "java.class:bbb");
        assertThat(byAlpha).containsExactly("java.class:aaa", "java.class:bbb", "java.class:zzz");
    }

    // ------------------------------------------------------------------------------------ O12

    @Test
    @DisplayName("O12 (NON-GATING characterisation): the quota collapse, pinned rather than guarded")
    void quotaCollapseIsCharacterisedNotAsserted() {
        // Research R2: a candidate reached by k seeds now floats to the top of ALL k orderings,
        // consuming k quota slots that de-duplicate to one row — so the union entering the global cap
        // can be SMALLER under coupling than under alphabetical.
        //
        // THIS TEST DOES NOT ASSERT A FLOOR. A lower returned count is the specified rule behaving
        // correctly, so a "never falls below alphabetical" assertion would either block a correct
        // implementation or force a fixture that never exercises the risk. Its job is to pin what the
        // shipped rule does, so a later change that alters it is visible in a diff.
        //
        // Four seeds; three callers shared by all four (degree 4), plus six seed-local callers each.
        List<Link> links = new ArrayList<>();
        List<RankedResult> seeds = new ArrayList<>();
        for (int s = 0; s < 4; s++) {
            seeds.add(seed("java.class:S" + s, 1.0));
            for (int i = 0; i < 6; i++) {
                links.add(link("java.class:local" + s + "_" + i, "java.class:S" + s, "calls"));
            }
            for (int c = 0; c < 3; c++) {
                links.add(link("java.class:shared" + c, "java.class:S" + s, "calls"));
            }
        }
        GraphSnapshot snapshot = snapshot(links.toArray(new Link[0]));

        List<String> byCoupling = ids(expand(coupling, seeds, snapshot));
        List<String> byAlpha = ids(expand(alphabetical, seeds, snapshot));

        // MEASURED BEFORE feature 319: coupling returned 11 rows where alphabetical returned 20. Each
        // seed spent 3 of its 5 quota slots on the three shared callers, which then merged to 3 rows —
        // 4 seeds × 5 = 20 slot-consumptions collapsing to 3 + (4 × 2 local) = 11.
        //
        // MEASURED AFTER: both return the full 25. **Feature 319's budget fill repairs the collapse
        // this test was written to characterise.** The slots the merge freed are handed back, so a
        // de-duplicating rule no longer costs the caller rows. That is an unlooked-for consequence of
        // fixing the covers ceiling, and it is recorded as a result rather than quietly absorbed —
        // feature 311 documented the collapse as specified-but-regrettable behaviour, and it is no
        // longer either.
        //
        // The test stays NON-GATING and keeps its name: its job is still to pin what the shipped rule
        // does so a later change is visible in a diff, and it still asserts no floor.
        assertThat(byCoupling).hasSize(GraphExpansionReranker.MAX_INJECTED);
        assertThat(byAlpha).hasSize(GraphExpansionReranker.MAX_INJECTED);
        assertThat(byCoupling.subList(0, 3))
                .containsExactly("java.class:shared0", "java.class:shared1", "java.class:shared2");
    }

    // -------------------------------------------------------------------------- FR-006 invariance

    @Test
    @DisplayName("FR-006: rows present under both rules carry identical scores and proof traces")
    void couplingNeverLeaksIntoTheScore() {
        GraphSnapshot snapshot = snapshot(
                link("java.class:aaa", "java.class:S", "calls"),
                link("java.class:zzz", "java.class:S", "calls"),
                link("java.class:zzz", "java.class:S", "injects"),
                link("java.class:zzz", "java.class:S", "tests"));

        List<RankedResult> byCoupling = expand(coupling, List.of(seed("java.class:S", 1.0)), snapshot);
        List<RankedResult> byAlpha = expand(alphabetical, List.of(seed("java.class:S", 1.0)), snapshot);

        for (RankedResult coupled : byCoupling) {
            RankedResult alpha = byAlpha.stream()
                    .filter(r -> r.artifactId().equals(coupled.artifactId())).findFirst().orElseThrow();
            assertThat(coupled.score())
                    .as("score of %s must not move with the ordering rule", coupled.artifactId())
                    .isEqualTo(alpha.score());
            assertThat(coupled.confidence()).isEqualTo(alpha.confidence());
            assertThat(coupled.explanation()).isEqualTo(alpha.explanation());
            assertThat(coupled.sourceLocation()).isEqualTo(alpha.sourceLocation());
        }
        // and the scores are the pre-311 values — 1.0 for an EXACT seed × EXACT edge
        assertThat(byCoupling).extracting(RankedResult::score).containsExactly(1.0, 1.0);
    }

    // ------------------------------------------------------------------------------------ helpers

    private List<RankedResult> expand(TieBreakRule rule, List<RankedResult> seeds, GraphSnapshot snapshot) {
        return reranker
                .expandWithProvenance(seeds, seeds, Set.of(), null, snapshot, ON, List.of(), rule)
                .rows();
    }

    private static List<String> ids(List<RankedResult> rows) {
        return rows.stream().map(RankedResult::artifactId).toList();
    }
}
