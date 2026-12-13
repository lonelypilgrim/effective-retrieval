package io.effective.retrieval.core.api.model;

import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Feature 299 (T004): {@link RetrievalControls#subjectSeed} defaults, wither, and back-compat ctor. */
class RetrievalControlsSubjectSeedTest {

    @Test
    void defaultsSubjectSeedFalse() {
        assertThat(RetrievalControls.defaults().subjectSeed()).isFalse();
    }

    @Test
    void backCompatCollapseMembersCtorPinsPrior20ArgFormAndDefaultsSubjectSeedFalse() {
        // The prior canonical 20-arg signature ending in collapseMembers must still compile positionally
        // and default subjectSeed=false (byte-identical back-compat).
        RetrievalControls controls = new RetrievalControls(0.25, 20, 32768, 8, 8, 200, true, Set.of(),
                Set.of(), DetailLevel.STANDARD, QueryFilters.empty(), false, false, false, null, Set.of(),
                false, false, true, false);
        assertThat(controls.subjectSeed()).isFalse();
        assertThat(controls.collapseMembers()).isFalse();
        assertThat(controls.roleDemote()).isTrue();
    }

    @Test
    void withSubjectSeedTrueRoundTripsAndPreservesOtherFields() {
        RetrievalControls base = RetrievalControls.defaults()
                .withGraphExpand(true)
                .withImplExpand(true)
                .withRecallFloor(true)
                .withCollapseMembers(true);
        RetrievalControls toggled = base.withSubjectSeed(true);

        assertThat(toggled.subjectSeed()).isTrue();
        assertThat(toggled.graphExpand()).isTrue();
        assertThat(toggled.implExpand()).isTrue();
        assertThat(toggled.recallFloor()).isTrue();
        assertThat(toggled.collapseMembers()).isTrue();
        assertThat(toggled.roleDemote()).isEqualTo(base.roleDemote());
        assertThat(toggled.maxResults()).isEqualTo(base.maxResults());

        assertThat(toggled.withSubjectSeed(false).subjectSeed()).isFalse();
    }

    @Test
    void everyWitherPreservesSubjectSeed() {
        RetrievalControls seeded = RetrievalControls.defaults().withSubjectSeed(true);
        assertThat(seeded.withGraphExpand(true).subjectSeed()).isTrue();
        assertThat(seeded.withImplExpand(true).subjectSeed()).isTrue();
        assertThat(seeded.withIncludeLexical(true).subjectSeed()).isTrue();
        assertThat(seeded.withIncludeFuzzyMatches(true).subjectSeed()).isTrue();
        assertThat(seeded.withMinConfidence(Confidence.HEURISTIC).subjectSeed()).isTrue();
        assertThat(seeded.withPhaseFilter(Set.of(MatchPhase.BM25)).subjectSeed()).isTrue();
        assertThat(seeded.withRecallFloor(true).subjectSeed()).isTrue();
        assertThat(seeded.withRoleDemote(false).subjectSeed()).isTrue();
        assertThat(seeded.withCollapseMembers(true).subjectSeed()).isTrue();
        assertThat(seeded.withDetailLevel(DetailLevel.FULL).subjectSeed()).isTrue();
        assertThat(seeded.withQueryFilters(QueryFilters.empty()).subjectSeed()).isTrue();
    }
}
