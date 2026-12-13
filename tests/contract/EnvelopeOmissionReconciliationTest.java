package contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 386 (T020, FR-005/US3): a clipped field says how much it withheld, and the arithmetic
 * closes.
 *
 * <p>The two carriers report in DIFFERENT units, and that is not an inconsistency to be tidied away:
 * one clipped a string and the other dropped list entries, so characters and entries are the only
 * counts that can reconcile against what was actually cut. A single count in one unit would leave
 * the other carrier's omission unquantified.
 */
class EnvelopeOmissionReconciliationTest {

    @TempDir
    Path projectRoot;

    private static final String PREFIX = "search '";
    private static final String SUFFIX = "' --cursor <pageInfo.cursor>";

    @Test
    void aClippedFollowupCarriesAPlaceholderAndNeverATruncatedQuery() {
        RetrievalService service = EnvelopeEchoBaselineFixture.fixtureService(projectRoot);
        String query = EnvelopeEchoBaselineFixture.queryOf(4000);
        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                query, null, null, EnvelopeEchoBaselineFixture.controls("verbatim"));

        String followup = response.continuation().followupQuery();
        assertThat(followup).startsWith(PREFIX).endsWith(SUFFIX);
        String echo = followup.substring(PREFIX.length(), followup.length() - SUFFIX.length());

        // THE correctness rule, and the reason this is not a prefix test. followupQuery is formatted
        // as a command, and the query is folded into the cursor fingerprint -- so a TRUNCATED query
        // here is not a shorter command, it is one that silently returns page one forever. The final
        // review found that; the feature's original design truncated.
        assertThat(echo)
                .as("a clipped echo must be a placeholder, never a prefix of the real query")
                .isEqualTo("<your original query>");

        // And the whole query is reported withheld, because none of it was carried.
        assertThat(response.continuation().omittedQueryCharacters())
                .isEqualTo(query.codePointCount(0, query.length()));
    }

    @Test
    void anEchoThatFitsIsCarriedWholeAndReportsNoOmission() {
        // The other side of all-or-nothing: within the budget the query is echoed EXACTLY, so an
        // agent reading the field gets a command it can actually run.
        RetrievalService service = EnvelopeEchoBaselineFixture.fixtureService(projectRoot);
        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                "OrderService placeOrder invoice", null, null,
                EnvelopeEchoBaselineFixture.controls("verbatim"));

        assertThat(response.continuation().followupQuery())
                .isEqualTo(PREFIX + "OrderService placeOrder invoice" + SUFFIX);
        assertThat(response.continuation().omittedQueryCharacters()).isNull();
    }

    @Test
    void withheldEntriesPlusRetainedEqualsTheUnclippedExpansion() {
        io.effective.retrieval.index.lucene.LuceneArtifactSearch lucene =
                EnvelopeEchoBaselineFixture.indexedSearch();
        RetrievalService service = EnvelopeEchoBaselineFixture.serviceOver(lucene, projectRoot);
        String query = EnvelopeEchoBaselineFixture.queryOf(4000);
        Map<String, Object> payload =
                EnvelopeEchoBaselineFixture.payload(service, query, "verbatim");

        Map<String, Object> hint = EnvelopeEchoBaselineFixture.expansionHint(payload);
        assertThat(hint).as("the expansion hint must fire for this query").isNotNull();
        @SuppressWarnings("unchecked")
        Map<String, Object> patch = (Map<String, Object>) hint.get("suggestedPatch");
        @SuppressWarnings("unchecked")
        List<String> retained = (List<String>) patch.get("querySearched");
        int omitted = ((Number) patch.get("omittedCount")).intValue();

        // The unclipped size is the tokenizer's own output for this query, taken from the search port
        // rather than re-derived here -- a second derivation could disagree with the one production
        // clipped, and then this sum would "reconcile" against the wrong total.
        int unclipped = unclippedExpansionSize(lucene, query);
        assertThat(retained.size() + omitted)
                .as("retained %d + omitted %d must equal the unclipped expansion of %d entries",
                        retained.size(), omitted, unclipped)
                .isEqualTo(unclipped);
        assertThat(omitted).as("a clip that omitted nothing did not fire").isPositive();
    }

    @Test
    void anUnclippedResponseCarriesNeitherOmissionKey() {
        RetrievalService service = EnvelopeEchoBaselineFixture.fixtureService(projectRoot);
        Map<String, Object> payload = EnvelopeEchoBaselineFixture.payload(
                service, "OrderService placeOrder invoice", "verbatim");

        // Asserted, not guarded on -- the same pattern EnvelopeInBudgetNoClipTest removed. A
        // regression that dropped either carrier would have satisfied both `if`s by skipping them.
        Object continuation = payload.get("continuation");
        assertThat(continuation).as("the continuation must be present to say it withheld nothing")
                .isInstanceOf(Map.class);
        assertThat(((Map<?, ?>) continuation).get("omittedQueryCharacters")).isNull();

        Map<String, Object> hint = EnvelopeEchoBaselineFixture.expansionHint(payload);
        assertThat(hint).as("the expansion hint must fire for this query").isNotNull();
        @SuppressWarnings("unchecked")
        Map<String, Object> patch = (Map<String, Object>) hint.get("suggestedPatch");
        assertThat(patch).doesNotContainKey("omittedCount");
    }

    /**
     * The tokenizer's own expansion for this query, filtered exactly as the hint filters it, taken
     * from the SAME indexed port production consulted.
     */
    private static int unclippedExpansionSize(
            io.effective.retrieval.index.lucene.LuceneArtifactSearch lucene, String query) {
        return (int) lucene.issuedQueryTokens(query).stream()
                .filter(token -> token.length() >= 2)
                .count();
    }
}
