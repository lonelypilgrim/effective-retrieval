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
 * Feature 311 — oracle **O2** (spec FR-004, contract S1): the coupling identity key is the distinct
 * {@code (seed, linkType, candidate)} triple, and it is the SAME key at both bounded selections.
 *
 * <p>The spec pins this rather than leaving it to be decided in code because the two answers are
 * indistinguishable from the served output: nothing downstream reports a degree, so a per-seed quota
 * keying it one way and a global cap keying it another would produce a wrong order with no symptom.
 *
 * <p>Both assertions are made through the served appendix ORDER, which is the only observable. The
 * fixtures are built so that the expected order is different under each candidate keying, so a wrong
 * key fails rather than coincidentally agreeing.
 */
class CouplingDegreeKeyTest {

    private final GraphExpansionReranker reranker = new GraphExpansionReranker(new GraphTraversalService());
    private final TieBreakRule coupling = new SubjectCouplingTieBreak();

    @Test
    @DisplayName("two link types from one seed count as 2; two same-type edges count as 1")
    void differentLinkTypesCountTwiceAndSameTypeCollapses() {
        // One seed. `Both` reaches it by calls AND injects → coupling 2.
        // `Repeat` reaches it by two DISTINCT calls links → coupling 1 (same triple, collapsed).
        // Every candidate scores 1.0 (EXACT seed × EXACT edge), so ONLY coupling can order them —
        // and alphabetically `Both` < `Repeat`, so a broken same-type collapse (which would give
        // Repeat degree 2, tying with Both) is invisible in order. Add `Zulu` at degree 1 to make the
        // ordering falsifiable: expected is Both(2), then Repeat(1), then Zulu(1) by id.
        GraphSnapshot snapshot = snapshot(
                link("java.class:Both", "java.class:S", "calls"),
                link("java.class:Both", "java.class:S", "injects"),
                link("java.class:Repeat", "java.class:S", "calls", "site-1"),
                link("java.class:Repeat", "java.class:S", "calls", "site-2"),
                link("java.class:Zulu", "java.class:S", "calls"));

        List<RankedResult> appendix = expand(List.of(seed("java.class:S", 1.0)), snapshot);

        assertThat(appendix).extracting(RankedResult::artifactId)
                .containsExactly("java.class:Both", "java.class:Repeat", "java.class:Zulu");
        assertThat(appendix).extracting(RankedResult::score).containsExactly(1.0, 1.0, 1.0);
    }

    @Test
    @DisplayName("same-type collapse is load-bearing: Repeat must NOT outrank an alphabetically earlier peer")
    void sameTypeEdgesDoNotInflateDegree() {
        // `Alpha` has one calls edge (degree 1). `Repeat` has three calls edges from the SAME seed.
        // If edge INSTANCES were counted, Repeat would be degree 3 and would sort FIRST. With the
        // triple key both are degree 1 and the alphabetical fallback puts Alpha first.
        GraphSnapshot snapshot = snapshot(
                link("java.class:Alpha", "java.class:S", "calls"),
                link("java.class:Repeat", "java.class:S", "calls", "site-1"),
                link("java.class:Repeat", "java.class:S", "calls", "site-2"),
                link("java.class:Repeat", "java.class:S", "calls", "site-3"));

        List<RankedResult> appendix = expand(List.of(seed("java.class:S", 1.0)), snapshot);

        assertThat(appendix).extracting(RankedResult::artifactId)
                .containsExactly("java.class:Alpha", "java.class:Repeat");
    }

    @Test
    @DisplayName("the key is identical at the bounded selection — it keeps the coupled candidate")
    void theSameKeyGovernsThePerSeedQuota() {
        // Feature 319 enlarged this fixture, and the reason matters more than the numbers.
        //
        // It used to be SIX callers against a quota of five, so the quota did the excluding and the
        // rule decided which one fell out. Feature 319's budget fill hands unused global-cap slots
        // back to the seed, so with six callers and a cap of twenty-five NOTHING is excluded — both
        // rules would return the same six rows in a different order, and this test would have gone on
        // passing while no longer distinguishing the two rules at all. A test that cannot fail for the
        // reason it exists is worse than a deleted one, because it still reads like a guard.
        //
        // So the fixture now presents TWENTY-SIX callers against the cap of twenty-five. The bounded
        // selection is still contested, exactly one candidate is still excluded, and the rule still
        // decides which — which is feature 311's actual claim, and is also its motivating case (25 of
        // 344 equal-scoring callers) rather than the quota-sized miniature it was written as.
        List<Link> links = new ArrayList<>();
        // 25 degree-1 callers named so that `zzz.Coupled` sorts alphabetically LAST among them.
        for (int i = 0; i < 25; i++) {
            links.add(link(String.format("java.class:a%02d", i), "java.class:S", "calls"));
        }
        // The coupled caller: alphabetically last, but reached by TWO link types (degree 2).
        links.add(link("java.class:zzz.Coupled", "java.class:S", "calls"));
        links.add(link("java.class:zzz.Coupled", "java.class:S", "injects"));
        GraphSnapshot snapshot = snapshot(links.toArray(new Link[0]));

        List<RankedResult> coupled = expand(List.of(seed("java.class:S", 1.0)), snapshot);
        List<RankedResult> alpha = expandWith(new AlphabeticalTieBreak(),
                List.of(seed("java.class:S", 1.0)), snapshot);

        // The coupling rule KEEPS the coupled candidate and drops the alphabetically-last degree-1
        // caller; the alphabetical rule does the opposite. That difference is the whole feature.
        assertThat(coupled).extracting(RankedResult::artifactId)
                .contains("java.class:zzz.Coupled")
                .doesNotContain("java.class:a24");
        assertThat(alpha).extracting(RankedResult::artifactId)
                .contains("java.class:a24")
                .doesNotContain("java.class:zzz.Coupled");
        // Both bounded selections keep exactly MAX_INJECTED rows — the SIZE is rule-independent
        // (FR-013/S4); only which candidate is excluded differs.
        assertThat(coupled).hasSize(GraphExpansionReranker.MAX_INJECTED);
        assertThat(alpha).hasSize(GraphExpansionReranker.MAX_INJECTED);
    }

    @Test
    @DisplayName("degree accumulates ACROSS seeds — the property a seed-local count cannot express")
    void degreeIsCountedAcrossSeeds() {
        // Two seeds. `Shared` calls both (degree 2); `Only1`/`Only2` call one each (degree 1). Within
        // either seed's own candidate list, Shared and the local-only caller look identical — the
        // difference exists only across seeds, which is research R1a's whole point.
        GraphSnapshot snapshot = snapshot(
                link("java.class:zShared", "java.class:S1", "calls"),
                link("java.class:zShared", "java.class:S2", "calls"),
                link("java.class:aOnly1", "java.class:S1", "calls"),
                link("java.class:aOnly2", "java.class:S2", "calls"));

        List<RankedResult> appendix =
                expand(List.of(seed("java.class:S1", 1.0), seed("java.class:S2", 1.0)), snapshot);

        // zShared sorts LAST alphabetically and FIRST by coupling — an unambiguous discriminator.
        assertThat(appendix).extracting(RankedResult::artifactId)
                .containsExactly("java.class:zShared", "java.class:aOnly1", "java.class:aOnly2");
    }

    private List<RankedResult> expand(List<RankedResult> seeds, GraphSnapshot snapshot) {
        return expandWith(coupling, seeds, snapshot);
    }

    private List<RankedResult> expandWith(TieBreakRule rule, List<RankedResult> seeds,
            GraphSnapshot snapshot) {
        return reranker.expandWithProvenance(seeds, seeds, Set.of(), null, snapshot, ON, List.of(), rule)
                .rows();
    }
}
