package io.effective.retrieval.javaparse.spi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** Feature 242 (D5): the caller-scoped {@link CallSiteQuery} record's shape and null-safety. */
class CallSiteQueryTest {

    @Test
    void retainsAllFields() {
        CallSiteQuery query = new CallSiteQuery("com.ex.Caller", "run", 2, "foo", 1);
        assertThat(query.callerOwnerFqn()).isEqualTo("com.ex.Caller");
        assertThat(query.callerName()).isEqualTo("run");
        assertThat(query.callerArity()).isEqualTo(2);
        assertThat(query.calleeName()).isEqualTo("foo");
        assertThat(query.calleeArity()).isEqualTo(1);
    }

    @Test
    void rejectsNullOwner() {
        assertThatThrownBy(() -> new CallSiteQuery(null, "run", 0, "foo", 0))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void rejectsNullCalleeName() {
        assertThatThrownBy(() -> new CallSiteQuery("com.ex.Caller", "run", 0, null, 0))
                .isInstanceOf(NullPointerException.class);
    }

    // ---------------------------------------------------------------------------------------------
    // Feature 302 (FR-004): the optional source range.
    // ---------------------------------------------------------------------------------------------

    @Test
    void fiveArgumentFormStillCompilesAndMeansNoPositionKnown() {
        // The pre-302 construction form is the documented way to say "no position known". If this ever
        // stops compiling or starts meaning something else, every existing caller silently changes behavior.
        CallSiteQuery query = new CallSiteQuery("com.ex.Caller", "run", 2, "foo", 1);

        assertThat(query.range()).isNull();
        assertThat(query.hasValidRange()).isFalse();
    }

    @Test
    void sixArgumentFormRetainsTheRange() {
        CallSiteQuery query = new CallSiteQuery("com.ex.Caller", "run", 2, "foo", 1,
                new CallSiteQuery.Range(10, 12));

        assertThat(query.range()).isEqualTo(new CallSiteQuery.Range(10, 12));
        assertThat(query.range().beginLine()).isEqualTo(10);
        assertThat(query.range().endLine()).isEqualTo(12);
        assertThat(query.hasValidRange()).isTrue();
    }

    @Test
    void aSingleLineIsTheDegenerateRange() {
        CallSiteQuery.Range single = new CallSiteQuery.Range(7, 7);

        assertThat(single.valid()).isTrue();
        assertThat(single.contains(7)).isTrue();
        assertThat(single.contains(6)).isFalse();
        assertThat(single.contains(8)).isFalse();
    }

    @Test
    void containsIsInclusiveAtBothEnds() {
        CallSiteQuery.Range range = new CallSiteQuery.Range(10, 12);

        assertThat(range.contains(9)).isFalse();
        assertThat(range.contains(10)).isTrue();
        assertThat(range.contains(11)).isTrue();
        assertThat(range.contains(12)).isTrue();
        assertThat(range.contains(13)).isFalse();
    }

    @Test
    void invertedRangeIsInvalidAndMatchesNothingWithoutThrowing() {
        // FR-004: callers build ranges from parser positions that can be absent or odd. A malformed range
        // must degrade to "no position known", never throw.
        CallSiteQuery.Range inverted = new CallSiteQuery.Range(12, 10);

        assertThat(inverted.valid()).isFalse();
        assertThat(inverted.contains(10)).isFalse();
        assertThat(inverted.contains(11)).isFalse();
        assertThat(inverted.contains(12)).isFalse();
        assertThat(new CallSiteQuery("com.ex.Caller", "run", 0, "foo", 0, inverted).hasValidRange())
                .isFalse();
    }

    @Test
    void nonPositiveLinesAreInvalidBecauseSourceLinesAreOneBased() {
        assertThat(new CallSiteQuery.Range(0, 5).valid()).isFalse();
        assertThat(new CallSiteQuery.Range(-3, -1).valid()).isFalse();
        assertThat(new CallSiteQuery.Range(0, 5).contains(3)).isFalse();
        assertThat(new CallSiteQuery.Range(1, 5).valid()).isTrue();
    }

    @Test
    void anExplicitlyNullRangeIsEquivalentToTheFiveArgumentForm() {
        CallSiteQuery explicit = new CallSiteQuery("com.ex.Caller", "run", 2, "foo", 1, null);
        CallSiteQuery implicit = new CallSiteQuery("com.ex.Caller", "run", 2, "foo", 1);

        assertThat(explicit).isEqualTo(implicit);
        assertThat(explicit.hasValidRange()).isFalse();
    }

    @Test
    void callSiteLinesDefaultsToEmptyForAnEnricherThatIgnoresIt() {
        // The SPI addition is a `default` method, so a pre-302 implementor keeps compiling and behaves as
        // "no line information" — which routes to the unchanged whole-bucket path.
        JavaSemanticEnricher preFeature302Enricher = new JavaSemanticEnricher() {
            @Override
            public EnricherId id() {
                return EnricherId.SYMBOL_SOLVER;
            }

            @Override
            public boolean isAvailable(EnricherContext context) {
                return true;
            }

            @Override
            public java.util.Optional<TypeFacts> resolveType(TypeQuery query) {
                return java.util.Optional.empty();
            }

            @Override
            public java.util.Optional<MethodFacts> resolveCall(CallQuery query) {
                return java.util.Optional.empty();
            }
        };

        assertThat(preFeature302Enricher.callSiteLines(
                new CallerQuery("com.ex.Caller", "run", 2), "foo", 1)).isEmpty();
    }
}
