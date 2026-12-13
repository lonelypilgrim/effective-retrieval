package io.effective.retrieval.index.lucene;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.DEFAULT_CONTROLS;
import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;
import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.QueryBound;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Feature 385 (FR-012, SC-005): the probe-term skip — the site the failure census could not see.
 *
 * <p>This bound exists because the census was over failures that HAPPENED. A single long token
 * compiles into the same pathological automaton the whole query does, so the multi-token probe's
 * per-term wildcards and its containing-type join reach the same refusal — but only once the
 * contains tier, which always got there first, stops throwing.
 *
 * <p>The sabotage is site-specific. A shared escape in the guarded constructor would make every site
 * throw whenever any one bound was switched off, so no site could be falsified alone; the escape
 * therefore takes the calling site's own reason.
 */
class ProbeTermSkipIsolationTest {

    /** Two tokens, so the multi-token probe runs; the leading one cannot be compiled. */
    private static final String QUERY = "a".repeat(315) + " orderservice";

    @AfterEach
    void restoreBounds() {
        QueryShapeBounds.enableAllForTest();
    }

    private static LuceneArtifactSearch indexed() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(
                artifact("java.class:com.example.OrderService", "java.class", "orders", "OrderService",
                        "com.example.OrderService", "OrderService listAll customers",
                        "src/main/java/com/example/OrderService.java")), "generation-385");
        return search;
    }

    private static LuceneArtifactSearch.BoundedCandidates search() {
        LuceneArtifactSearch search = indexed();
        try {
            return search.searchCandidatesWithBounds(QUERY, null, null, DEFAULT_CONTROLS);
        } finally {
            search.close();
        }
    }

    @Test
    void anUncompilableProbeTermIsSkippedAndReportedUnderItsOwnCode() {
        QueryBound bound = search().bounds().stream()
                .filter(b -> b.reason().equals(SearchDiagnosticCodes.QUERY_BOUND_PROBE_TERMS_SKIPPED))
                .findFirst().orElseThrow();

        // EXACT counts. The first version asserted `dropped().isPositive()` and
        // `minimumMatchingNameLength().isNull()` — both of which QueryBound's own constructor already
        // guarantees for every instance that can exist, so the only real content was "a bound with
        // this reason exists". Production could have skipped the wrong term, or reported any numbers
        // at all, and it would have stayed green. Found by review, not by the test.
        //
        // One leading probe term (the 315-character token), and the containing-type join's MUST
        // wildcard built from the same token. The join reports its own skip first with dropped = 1;
        // the probe-term loop then reports one skipped of one, and recordBound keeps the larger.
        assertThat(bound.retained()).isZero();
        assertThat(bound.dropped()).isEqualTo(1);
        assertThat(bound.minimumMatchingNameLength()).isNull();
    }

    @Test
    void theQueryReturnsRatherThanRefusing() {
        // The point of the bound: the second token still finds its artifact even though the first
        // could not be compiled into a probe term.
        assertThat(search().results())
                .extracting(r -> r.artifactId())
                .contains("java.class:com.example.OrderService");
    }

    @Test
    void withoutThisSkipTheSameQueryThrowsAtTheMultiTokenProbe() {
        assertThat(QueryShapeBounds.disableForTest(
                SearchDiagnosticCodes.QUERY_BOUND_PROBE_TERMS_SKIPPED))
                .as("sabotage must be applied before its effect is asserted")
                .isTrue();

        LuceneArtifactSearch search = indexed();
        Throwable thrown;
        try {
            search.searchCandidatesWithBounds(QUERY, null, null, DEFAULT_CONTROLS);
            thrown = null;
        } catch (Throwable ex) {
            thrown = ex;
        } finally {
            search.close();
        }

        assertThat(thrown)
                .isInstanceOf(org.apache.lucene.util.automaton.TooComplexToDeterminizeException.class);
        // In the multi-token probe, NOT in the contains tier — whose own bound is still on. Without
        // this frame assertion the test would pass on a sabotage that broke a different site.
        assertThat(thrown.getStackTrace()).anySatisfy(frame ->
                assertThat(frame.getMethodName()).isIn("multiTokenProbe", "containingTypeJoin"));
        assertThat(QueryShapeBounds.isEnabled(
                SearchDiagnosticCodes.QUERY_BOUND_CONTAINS_TIER_SKIPPED))
                .as("the contains tier's bound stayed on, so this throw is this site's")
                .isTrue();
    }
}
