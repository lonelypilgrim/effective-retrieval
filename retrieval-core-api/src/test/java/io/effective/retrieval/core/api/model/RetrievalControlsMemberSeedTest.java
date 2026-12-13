package io.effective.retrieval.core.api.model;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 309 — the {@code memberSeed} control's default-off contract and its copy semantics.
 *
 * <p>The point of these tests is the compatibility promise, not the getter: five prior features added a
 * trailing boolean the same way, and each time the risk was a positional overload that silently changed
 * an existing call site's behaviour. Every overload is therefore checked to still produce
 * {@code memberSeed == false}.
 */
class RetrievalControlsMemberSeedTest {

    @Test
    void memberSeedDefaultsToFalseOnEveryPositionalOverload() {
        assertThat(new RetrievalControls(0.0, 10, 1024, 4, 4, 100, true, Set.of(), Set.of()).memberSeed())
                .isFalse();
        assertThat(new RetrievalControls(0.0, 10, 1024, 4, 4, 100, true, Set.of(), Set.of(),
                DetailLevel.STANDARD).memberSeed()).isFalse();
        assertThat(new RetrievalControls(0.0, 10, 1024, 4, 4, 100, true, Set.of(), Set.of(),
                DetailLevel.STANDARD, QueryFilters.empty()).memberSeed()).isFalse();
        assertThat(new RetrievalControls(0.0, 10, 1024, 4, 4, 100, true, Set.of(), Set.of(),
                DetailLevel.STANDARD, QueryFilters.empty(), false, true, false, null, Set.of())
                .memberSeed()).isFalse();
        assertThat(new RetrievalControls(0.0, 10, 1024, 4, 4, 100, true, Set.of(), Set.of(),
                DetailLevel.STANDARD, QueryFilters.empty(), false, true, false, null, Set.of(), true)
                .memberSeed()).isFalse();
        assertThat(new RetrievalControls(0.0, 10, 1024, 4, 4, 100, true, Set.of(), Set.of(),
                DetailLevel.STANDARD, QueryFilters.empty(), false, true, false, null, Set.of(), true,
                true, true, true).memberSeed()).isFalse();
        // The 21-arg form (the pre-309 canonical signature, ending in subjectSeed).
        assertThat(new RetrievalControls(0.0, 10, 1024, 4, 4, 100, true, Set.of(), Set.of(),
                DetailLevel.STANDARD, QueryFilters.empty(), false, true, false, null, Set.of(), true,
                true, true, true, true).memberSeed()).isFalse();
        assertThat(RetrievalControls.defaults().memberSeed()).isFalse();
    }

    @Test
    void withMemberSeedTogglesOnlyThatComponent() {
        RetrievalControls before = new RetrievalControls(0.3, 7, 2048, 5, 6, 150, false,
                Set.of("calls"), Set.of("java.class"), DetailLevel.FULL,
                new QueryFilters(Set.of("java.method"), null, Set.of("a"), Set.of("b"), null, Set.of()),
                true, true, true, Confidence.INFERRED, Set.of(MatchPhase.BM25), true, true, false, true,
                true);

        RetrievalControls after = before.withMemberSeed(true);

        assertThat(after.memberSeed()).isTrue();
        assertThat(before.memberSeed()).isFalse();
        // Every other component is carried across unchanged — asserted componentwise rather than by a
        // single equals(), which would pass if two components were swapped.
        assertThat(after.minScore()).isEqualTo(before.minScore());
        assertThat(after.maxResults()).isEqualTo(before.maxResults());
        assertThat(after.maxResponseSize()).isEqualTo(before.maxResponseSize());
        assertThat(after.maxHops()).isEqualTo(before.maxHops());
        assertThat(after.maxDepth()).isEqualTo(before.maxDepth());
        assertThat(after.bm25MaxCandidates()).isEqualTo(before.bm25MaxCandidates());
        assertThat(after.includeLowConfidence()).isEqualTo(before.includeLowConfidence());
        assertThat(after.allowedLinkTypes()).isEqualTo(before.allowedLinkTypes());
        assertThat(after.intermediateKinds()).isEqualTo(before.intermediateKinds());
        assertThat(after.detailLevel()).isEqualTo(before.detailLevel());
        assertThat(after.queryFilters()).isEqualTo(before.queryFilters());
        assertThat(after.includeFuzzyMatches()).isEqualTo(before.includeFuzzyMatches());
        assertThat(after.graphExpand()).isEqualTo(before.graphExpand());
        assertThat(after.includeLexical()).isEqualTo(before.includeLexical());
        assertThat(after.minConfidence()).isEqualTo(before.minConfidence());
        assertThat(after.phaseFilter()).isEqualTo(before.phaseFilter());
        assertThat(after.implExpand()).isEqualTo(before.implExpand());
        assertThat(after.recallFloor()).isEqualTo(before.recallFloor());
        assertThat(after.roleDemote()).isEqualTo(before.roleDemote());
        assertThat(after.collapseMembers()).isEqualTo(before.collapseMembers());
        assertThat(after.subjectSeed()).isEqualTo(before.subjectSeed());
    }

    @Test
    void withMemberSeedIsIndependentOfWithSubjectSeed() {
        RetrievalControls base = RetrievalControls.defaults();

        assertThat(base.withMemberSeed(true).subjectSeed()).isFalse();
        assertThat(base.withSubjectSeed(true).memberSeed()).isFalse();
        assertThat(base.withSubjectSeed(true).withMemberSeed(true).memberSeed()).isTrue();
        assertThat(base.withSubjectSeed(true).withMemberSeed(true).subjectSeed()).isTrue();
    }

    @Test
    void theTwoMemberSeedDiagnosticCodesAreRegistered() {
        assertThat(SearchDiagnosticCodes.all())
                .contains(SearchDiagnosticCodes.MEMBER_SEED_APPLIED,
                        SearchDiagnosticCodes.MEMBER_SEED_NOT_APPLIED);
        assertThat(SearchDiagnosticCodes.MEMBER_SEED_APPLIED).isEqualTo("member_seed.applied");
        assertThat(SearchDiagnosticCodes.MEMBER_SEED_NOT_APPLIED).isEqualTo("member_seed.not_applied");
    }

    @Test
    void theNotAppliedReasonSetIsClosedAndInPrecedenceOrder() {
        List<String> reasons = SearchDiagnosticCodes.MEMBER_SEED_NOT_APPLIED_REASONS;

        assertThat(reasons).containsExactly("expansion_off", "subject_seed_off", "snapshot_unavailable",
                "no_type_subject", "no_eligible_member");
        assertThat(reasons).doesNotHaveDuplicates();
    }
}
