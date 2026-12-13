package contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.QueryGuardBounds;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 386 (T012, SC-008, FR-004): the one query-text carrier this feature deliberately does NOT
 * clip still has to be bounded -- by somebody.
 *
 * <h2>Why this test exists at all</h2>
 *
 * <p>{@code queryReduction} is on the census allowlist, and an allowlist entry is an admission that
 * a key may vary. Without a separate bound on it, "allowlisted" would quietly mean "unbounded", and
 * the census would be clearing the exact field this feature declines to touch. It is bounded, but by
 * feature 384's output cap rather than by anything here, and that is worth pinning where a reader
 * can see it.
 *
 * <h2>Why the mode is pinned to {@code auto}</h2>
 *
 * <p>Because {@code queryReduction} does not exist under {@code verbatim}. An unpinned test would
 * compare an absent key at 2,000 characters with an absent key at 4,000, find them identical, and
 * pass having asserted nothing whatsoever.
 */
class EnvelopeQueryReductionBoundTest {

    @TempDir
    Path projectRoot;

    @Test
    void theReportedExecutedQueryIsPresentAndBoundedByFeature384sOutputCap() {
        RetrievalService service = EnvelopeEchoBaselineFixture.fixtureService(projectRoot);
        Map<String, Object> payload = EnvelopeEchoBaselineFixture.payload(
                service, EnvelopeEchoBaselineFixture.queryOf(4000), "auto");

        Object reduction = payload.get("queryReduction");
        assertThat(reduction)
                .as("this test is vacuous unless the field is actually present -- pin the mode")
                .isInstanceOf(Map.class);
        String executed = String.valueOf(((Map<?, ?>) reduction).get("executedQuery"));
        assertThat(executed.codePointCount(0, executed.length()))
                .as("bounded by feature 384, not by this feature")
                .isLessThanOrEqualTo(QueryGuardBounds.OUTPUT_CAP);
    }

    @Test
    void itDoesNotGrowOnceExtractionHasSaturated() {
        // Byte-equality across the WHOLE sweep would be the wrong assertion: below 1,001 characters
        // the field is absent entirely, and between there and saturation its size genuinely varies
        // with content. Both poles here are past saturation, where flatness is a real invariant.
        RetrievalService service = EnvelopeEchoBaselineFixture.fixtureService(projectRoot);
        int at2000 = EnvelopeEchoBaselineFixture.attributed(EnvelopeEchoBaselineFixture.payload(
                service, EnvelopeEchoBaselineFixture.queryOf(2000), "auto"), "queryReduction");
        int at4000 = EnvelopeEchoBaselineFixture.attributed(EnvelopeEchoBaselineFixture.payload(
                service, EnvelopeEchoBaselineFixture.queryOf(4000), "auto"), "queryReduction");
        assertThat(at2000).isPositive();
        assertThat(at4000).isEqualTo(at2000);
    }
}
