package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.QueryFilters;
import io.effective.retrieval.core.api.model.RetrievalControls;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 335 (T020 / RC-005 case 7-prod) — the controls the {@code assemble_related_context} seed port hands
 * to the shared search path.
 *
 * <p><b>Why this test exists, and what happened without it.</b> The plan's critique gate raised a Critical:
 * one edit wires both dropped signals, so wiring the kind set and forgetting the row budget would go
 * unnoticed. That was then confirmed by sabotage rather than argument — with {@code withMaxResults} removed
 * and {@code withQueryFilters} left in place, <b>all 21 other cases stayed green</b>: the wired kind cases,
 * the assembler-level arity case, and the byte-identity oracle. This is the only test in the feature that
 * fails under that sabotage.
 *
 * <p><b>Why it must assert the controls rather than a packet.</b> The arity's effect is invisible in a packet
 * whenever three or more of the leading rows resolve, because the seed loop breaks at three — which is the
 * common case, and exactly the incidence feature 320 measured at zero across 66 roster queries. Asserting the
 * packet would therefore have produced a test that cannot fail. Asserting the constructed controls observes
 * the parameter at the one place it was historically dropped.
 */
class SeedSearchControlsTest {

    @Test
    void theRowBudgetReachesTheSearchExactly() {
        assertThat(RetrievalService.seedSearchControls(100, Set.of()).maxResults())
                .as("a caller asking for 100 candidate rows must not be served RetrievalControls' default "
                        + "of 20 — the defect this feature removes (FR-007)")
                .isEqualTo(100);
        assertThat(RetrievalService.seedSearchControls(5, Set.of()).maxResults()).isEqualTo(5);
        assertThat(RetrievalService.seedSearchControls(25, Set.of()).maxResults()).isEqualTo(25);
    }

    @Test
    void theInclusionSetReachesTheSearchAsAKindFilter() {
        QueryFilters filters =
                RetrievalService.seedSearchControls(20, Set.of("java.method", "test.junit.method"))
                        .queryFilters();

        assertThat(filters.kindFilter())
                .as("kinds must ride QueryFilters, not the positional single-String kindFilter argument, "
                        + "which could carry only the first of them")
                .containsExactlyInAnyOrder("java.method", "test.junit.method");
        assertThat(filters.producerFilter()).isEmpty();
        assertThat(filters.requiredTokens()).isEmpty();
        assertThat(filters.prohibitedTokens()).isEmpty();
        assertThat(filters.pathFilter()).isEmpty();
    }

    @Test
    void bothSignalsRideTheSameControlsObject() {
        RetrievalControls controls = RetrievalService.seedSearchControls(42, Set.of("db.table"));

        assertThat(controls.maxResults()).isEqualTo(42);
        assertThat(controls.queryFilters().kindFilter()).containsExactly("db.table");
    }

    @Test
    void anEmptyInclusionSetIsStructurallyInertRatherThanGuarded() {
        // The FR-005(a) argument in one assertion: at the pre-feature arity with no kinds, the constructed
        // controls are EQUAL to defaults(), so inertness needs no conditional branch at the wiring site.
        // A guard could rot; a value equality cannot.
        assertThat(RetrievalService.seedSearchControls(20, Set.of()))
                .isEqualTo(RetrievalControls.defaults());
        assertThat(RetrievalService.seedSearchControls(20, null))
                .as("a null inclusion set behaves as no narrowing, not as a crash")
                .isEqualTo(RetrievalControls.defaults());
    }

    @Test
    void noOtherControlIsDisturbed() {
        RetrievalControls defaults = RetrievalControls.defaults();
        RetrievalControls seed = RetrievalService.seedSearchControls(77, Set.of("java.class"));

        assertThat(seed.minScore()).isEqualTo(defaults.minScore());
        assertThat(seed.maxResponseSize()).isEqualTo(defaults.maxResponseSize());
        assertThat(seed.graphExpand())
                .as("the seed port must not re-open the retrieval posture question feature 320 closed")
                .isEqualTo(defaults.graphExpand());
        assertThat(seed.subjectSeed()).isEqualTo(defaults.subjectSeed());
        assertThat(seed.includeFuzzyMatches()).isEqualTo(defaults.includeFuzzyMatches());
        assertThat(seed.detailLevel()).isEqualTo(defaults.detailLevel());
    }

    /**
     * Feature 336: the two flags the seed suppression pass actually reads. Nothing asserted either before
     * this feature, so a change to {@code defaults()} could have switched the message-bundle demoter off
     * — or turned the recall floor on — for every packet, silently, with the whole suite still green.
     */
    @Test
    void theTwoControlsThatDecideWhatSeedSuppressionDoesArePinned() {
        RetrievalControls seed = RetrievalService.seedSearchControls(20, Set.of("java.class"));

        assertThat(seed.roleDemote())
                .as("feature 296's message-bundle demoter is ON, matching every served surface")
                .isTrue();
        assertThat(seed.recallFloor())
                .as("feature 295's recall floor stays OFF here, matching search_artifacts' served default;"
                        + " turning it on for packets alone would diverge the packet from the served"
                        + " posture in the opposite direction to the defect this feature fixes")
                .isFalse();
    }
}
