package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.QueryBound;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Feature 385 (T042/T044, FR-013): the structured-content per-token clause loop, exercised at
 * its own call site.
 *
 * <p>This cap is LATENT on any ordinary query: it needs about a thousand distinct tokens, while the
 * text-scoring fan-out reaches its own ceiling at 342 and would be the bound that actually fires. An
 * end-to-end test naming this cap would therefore be asserting the fan-out's, and would stay green
 * with this cap deleted — which is why the assertions below name this code specifically, and why the
 * sabotage disables only this bound.
 */
class ContentTokenCapIsolationTest {

    @AfterEach
    void restoreBounds() {
        QueryShapeBounds.enableAllForTest();
    }

    private static QueryBound bound() {
        return LatentCapFixture.boundsFor(LatentCapFixture.distinctWords(LatentCapFixture.TOKENS))
                .stream()
                .filter(b -> b.reason().equals(SearchDiagnosticCodes.QUERY_BOUND_CONTENT_TOKENS_CAPPED))
                .findFirst().orElseThrow();
    }

    @Test
    void theLoopIsCappedAtItsOwnBuildersCeilingAndReportsItsOwnCode() {
        QueryBound bound = bound();
        // This builder starts empty, so its budget is the whole ceiling — a different number from the
        // probe loop's 1,020, and that difference is the evidence the caps are per-builder rather
        // than one shared pool.
        assertThat(bound.retained()).isEqualTo(1024);
        assertThat(bound.dropped()).isEqualTo(LatentCapFixture.TOKENS - 1024);
        assertThat(bound.minimumMatchingNameLength()).isNull();
    }

    @Test
    void withoutThisCapTheSameQueryThrowsAtThisLoop() {
        assertThat(QueryShapeBounds.disableForTest(
                SearchDiagnosticCodes.QUERY_BOUND_CONTENT_TOKENS_CAPPED))
                .as("sabotage must be applied before its effect is asserted")
                .isTrue();

        Throwable thrown = LatentCapFixture.throwableFor(
                LatentCapFixture.distinctWords(LatentCapFixture.TOKENS));

        assertThat(thrown).isInstanceOf(org.apache.lucene.search.IndexSearcher.TooManyClauses.class);
        // And it threw at THIS loop. Without the frame assertion this test would pass with the probe
        // or presence cap deleted instead — they all throw the same exception type.
        assertThat(thrown.getStackTrace()).anySatisfy(frame ->
                assertThat(frame.getMethodName()).isEqualTo("contentMatches"));
    }
}
