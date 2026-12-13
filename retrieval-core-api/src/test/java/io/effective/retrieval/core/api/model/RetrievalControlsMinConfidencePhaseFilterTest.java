package io.effective.retrieval.core.api.model;

import java.util.LinkedHashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Feature 289 (FR-006/FR-009/FR-017): the additive {@code minConfidence}/{@code phaseFilter} controls
 * (16th/17th... actually 15th/16th components — 14 -&gt; 16 canonical). Mirrors the
 * {@code RetrievalControlsGraphExpandTest}/{@code RetrievalControlsIncludeLexicalTest} template.
 */
class RetrievalControlsMinConfidencePhaseFilterTest {

    @Test
    void backCompatFourteenArgConstructorDefaultsMinConfidenceNullAndPhaseFilterEmpty() {
        RetrievalControls controls = new RetrievalControls(0.25, 20, 32768, 8, 8, 200,
                true, Set.of(), Set.of(), DetailLevel.FULL, QueryFilters.empty(), false, false, false);
        assertThat(controls.minConfidence()).isNull();
        assertThat(controls.phaseFilter()).isEmpty();
    }

    @Test
    void defaultsYieldsMinConfidenceNullAndPhaseFilterEmptyAndEveryOtherFieldPreFeatureIdentical() {
        RetrievalControls defaults = RetrievalControls.defaults();

        assertThat(defaults.minConfidence()).isNull();
        assertThat(defaults.phaseFilter()).isEmpty();
        // The rest of the pre-289 field vector is untouched.
        assertThat(defaults.minScore()).isEqualTo(0.25);
        assertThat(defaults.maxResults()).isEqualTo(20);
        assertThat(defaults.maxResponseSize()).isEqualTo(32768);
        assertThat(defaults.maxHops()).isEqualTo(8);
        assertThat(defaults.maxDepth()).isEqualTo(8);
        assertThat(defaults.bm25MaxCandidates()).isEqualTo(200);
        assertThat(defaults.includeLowConfidence()).isTrue();
        assertThat(defaults.allowedLinkTypes()).isEmpty();
        assertThat(defaults.intermediateKinds()).isEmpty();
        assertThat(defaults.detailLevel()).isEqualTo(DetailLevel.STANDARD);
        assertThat(defaults.queryFilters()).isEqualTo(QueryFilters.empty());
        assertThat(defaults.includeFuzzyMatches()).isFalse();
        assertThat(defaults.graphExpand()).isFalse();
        assertThat(defaults.includeLexical()).isFalse();
    }

    @Test
    void withMinConfidenceCopiesThroughEveryOtherFieldUnchanged() {
        RetrievalControls base = RetrievalControls.defaults()
                .withIncludeFuzzyMatches(true)
                .withGraphExpand(true)
                .withIncludeLexical(true)
                .withPhaseFilter(Set.of(MatchPhase.BM25))
                .withQueryFilters(new QueryFilters(Set.of("java.method"), Set.of(), Set.of(), Set.of(),
                        TestScope.PROD, Set.of()))
                .withDetailLevel(DetailLevel.FULL);

        RetrievalControls floored = base.withMinConfidence(Confidence.INFERRED);

        assertThat(floored.minConfidence()).isEqualTo(Confidence.INFERRED);
        assertThat(base.minConfidence()).isNull();
        assertThat(floored.phaseFilter()).isEqualTo(base.phaseFilter());
        assertThat(floored.minScore()).isEqualTo(base.minScore());
        assertThat(floored.maxResults()).isEqualTo(base.maxResults());
        assertThat(floored.maxResponseSize()).isEqualTo(base.maxResponseSize());
        assertThat(floored.maxHops()).isEqualTo(base.maxHops());
        assertThat(floored.maxDepth()).isEqualTo(base.maxDepth());
        assertThat(floored.bm25MaxCandidates()).isEqualTo(base.bm25MaxCandidates());
        assertThat(floored.includeLowConfidence()).isEqualTo(base.includeLowConfidence());
        assertThat(floored.allowedLinkTypes()).isEqualTo(base.allowedLinkTypes());
        assertThat(floored.intermediateKinds()).isEqualTo(base.intermediateKinds());
        assertThat(floored.detailLevel()).isEqualTo(base.detailLevel());
        assertThat(floored.queryFilters()).isEqualTo(base.queryFilters());
        assertThat(floored.includeFuzzyMatches()).isEqualTo(base.includeFuzzyMatches());
        assertThat(floored.graphExpand()).isEqualTo(base.graphExpand());
        assertThat(floored.includeLexical()).isEqualTo(base.includeLexical());
    }

    @Test
    void withPhaseFilterCopiesThroughEveryOtherFieldUnchangedIncludingMinConfidence() {
        RetrievalControls base = RetrievalControls.defaults()
                .withMinConfidence(Confidence.EXACT)
                .withIncludeFuzzyMatches(true)
                .withGraphExpand(true)
                .withDetailLevel(DetailLevel.FULL);

        RetrievalControls excluding = base.withPhaseFilter(Set.of(MatchPhase.GRAPH, MatchPhase.BM25));

        assertThat(excluding.phaseFilter()).containsExactlyInAnyOrder(MatchPhase.GRAPH, MatchPhase.BM25);
        assertThat(base.phaseFilter()).isEmpty();
        assertThat(excluding.minConfidence()).isEqualTo(base.minConfidence());
        assertThat(excluding.minScore()).isEqualTo(base.minScore());
        assertThat(excluding.maxResults()).isEqualTo(base.maxResults());
        assertThat(excluding.detailLevel()).isEqualTo(base.detailLevel());
        assertThat(excluding.includeFuzzyMatches()).isEqualTo(base.includeFuzzyMatches());
        assertThat(excluding.graphExpand()).isEqualTo(base.graphExpand());
        assertThat(excluding.includeLexical()).isEqualTo(base.includeLexical());
    }

    @Test
    void otherWithersThreadMinConfidenceAndPhaseFilterThrough() {
        RetrievalControls controls = RetrievalControls.defaults()
                .withMinConfidence(Confidence.HEURISTIC)
                .withPhaseFilter(Set.of(MatchPhase.GRAPH));

        assertThat(controls.withDetailLevel(DetailLevel.SUMMARY).minConfidence()).isEqualTo(Confidence.HEURISTIC);
        assertThat(controls.withDetailLevel(DetailLevel.SUMMARY).phaseFilter()).containsExactly(MatchPhase.GRAPH);
        assertThat(controls.withQueryFilters(QueryFilters.empty()).minConfidence()).isEqualTo(Confidence.HEURISTIC);
        assertThat(controls.withIncludeFuzzyMatches(true).phaseFilter()).containsExactly(MatchPhase.GRAPH);
        assertThat(controls.withGraphExpand(true).minConfidence()).isEqualTo(Confidence.HEURISTIC);
        assertThat(controls.withIncludeLexical(true).phaseFilter()).containsExactly(MatchPhase.GRAPH);
    }

    @Test
    void nullPhaseFilterNormalizesToAnEmptyImmutableSet() {
        RetrievalControls controls = new RetrievalControls(0.25, 20, 32768, 8, 8, 200,
                true, Set.of(), Set.of(), DetailLevel.FULL, QueryFilters.empty(), false, false, false,
                null, null);

        assertThat(controls.phaseFilter()).isEmpty();
        assertThatThrownBy(() -> controls.phaseFilter().add(MatchPhase.BM25))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void explicitPhaseFilterSetIsAlsoUnmodifiable() {
        Set<MatchPhase> mutable = new LinkedHashSet<>(Set.of(MatchPhase.BM25));
        RetrievalControls controls = RetrievalControls.defaults().withPhaseFilter(mutable);

        assertThatThrownBy(() -> controls.phaseFilter().add(MatchPhase.GRAPH))
                .isInstanceOf(UnsupportedOperationException.class);
        // Defensive copy: mutating the caller's set afterward must not leak into the controls.
        mutable.add(MatchPhase.GRAPH);
        assertThat(controls.phaseFilter()).containsExactly(MatchPhase.BM25);
    }

    @Test
    void compactCtorAppliesNoValidationToMinConfidenceAnyEnumValueOrNullIsValid() {
        for (Confidence c : Confidence.values()) {
            RetrievalControls controls = RetrievalControls.defaults().withMinConfidence(c);
            assertThat(controls.minConfidence()).isEqualTo(c);
        }
        assertThat(RetrievalControls.defaults().withMinConfidence(null).minConfidence()).isNull();
    }

    @Test
    void weightBandHelperSanityExactAndManualShareTheTopWeight() {
        assertThat(Confidence.EXACT.weight()).isEqualTo(Confidence.MANUAL.weight());
        assertThat(Confidence.EXACT.weight()).isGreaterThan(Confidence.INFERRED.weight());
        assertThat(Confidence.INFERRED.weight()).isGreaterThan(Confidence.HEURISTIC.weight());
    }

    @Test
    void searchDiagnosticCodesAllContainsBothNewClosedCodes() {
        assertThat(SearchDiagnosticCodes.all())
                .contains(SearchDiagnosticCodes.INVALID_MIN_CONFIDENCE, SearchDiagnosticCodes.INVALID_PHASE);
    }
}
