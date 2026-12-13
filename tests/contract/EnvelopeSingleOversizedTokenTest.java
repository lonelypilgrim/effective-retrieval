package contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 386 (T021, FR-005b): when not even one expansion entry fits, the list comes back EMPTY
 * with the whole expansion counted as omitted -- never a trimmed token.
 *
 * <h2>A measured fact that decides how this test has to be written</h2>
 *
 * <p>The analyzer caps a token at <strong>255 characters</strong>, measured: a 3,000-character
 * single identifier still produces a longest issued token of exactly 255. The expansion share on a
 * generous page budget is larger than that, so on a generous budget at least one entry ALWAYS fits
 * and the empty-list case is unreachable. Written the obvious way -- one huge identifier, generous
 * budget -- this test would have passed while never once exercising the branch it is named for.
 *
 * <p>So the empty case is driven where it genuinely occurs: a tight page budget, where the share
 * falls below a single token's cost. Both regimes are pinned below, because the reason the first one
 * cannot produce an empty list is itself worth keeping.
 */
class EnvelopeSingleOversizedTokenTest {

    @TempDir
    Path projectRoot;

    /** Cap chosen so what is left of the page is smaller than one 255-character token. */
    private static final int TIGHT_CAP = 36_000;

    /** One enormous camelCase identifier. */
    private static String oneHugeIdentifier() {
        StringBuilder b = new StringBuilder("OrderService");
        while (b.length() < 3000) {
            b.append("Handler").append("Resolver").append("Delegate");
        }
        return b.toString();
    }

    @Test
    void theAnalyzerCapsATokenAtTwoHundredAndFiftyFiveCharacters() {
        // The premise the rest of this class rests on, asserted rather than assumed. If the analyzer
        // configuration ever changed, the test below would silently stop testing its branch.
        List<String> issued =
                EnvelopeEchoBaselineFixture.indexedSearch().issuedQueryTokens(oneHugeIdentifier());
        assertThat(issued).isNotEmpty();
        assertThat(issued.stream().mapToInt(String::length).max().orElse(0))
                .as("a 3,000-character identifier still yields no token longer than the analyzer's cap")
                .isEqualTo(255);
    }

    @Test
    void onAGenerousBudgetAtLeastOneEntryAlwaysFits() {
        RetrievalService service = EnvelopeEchoBaselineFixture.fixtureService(projectRoot);
        Map<String, Object> patch = patchOf(service, oneHugeIdentifier(), 10_000_000);

        @SuppressWarnings("unchecked")
        List<String> retained = (List<String>) patch.get("querySearched");
        assertThat(retained)
                .as("the share exceeds a 255-character token, so the empty case cannot arise here")
                .isNotEmpty();
        assertThat(((Number) patch.get("omittedCount")).intValue()).isPositive();
    }

    @Test
    void whenNotEvenOneEntryFitsTheListIsEmptyAndTheWholeExpansionIsCounted() {
        String query = oneHugeIdentifier();
        io.effective.retrieval.index.lucene.LuceneArtifactSearch lucene =
                EnvelopeEchoBaselineFixture.indexedSearch();
        RetrievalService service = EnvelopeEchoBaselineFixture.serviceOver(lucene, projectRoot);
        Map<String, Object> patch = patchOf(service, query, TIGHT_CAP);

        @SuppressWarnings("unchecked")
        List<String> retained = (List<String>) patch.get("querySearched");
        assertThat(retained)
                .as("no entry fits, so the list is empty -- NOT a trimmed token. A shortened "
                        + "identifier is a different symbol, and this hint exists so an agent can "
                        + "re-issue one of these terms.")
                .isEmpty();

        int unclipped = (int) lucene.issuedQueryTokens(query).stream()
                .filter(token -> token.length() >= 2)
                .count();
        assertThat(((Number) patch.get("omittedCount")).intValue())
                .as("with nothing retained, the omitted count is the whole expansion")
                .isEqualTo(unclipped);
    }

    @Test
    void anEmptyTokenListDoesNotAdviseReissuingOneOfItsTerms() {
        // Found by the final review. When the budget left room for no terms, the standing message
        // still said "re-issue with a single expansion term to narrow results" over a list the
        // serializer had dropped for being empty -- advice pointing at nothing. Advice an agent
        // cannot act on is worse than none.
        RetrievalService service = EnvelopeEchoBaselineFixture.fixtureService(projectRoot);
        Map<String, Object> payload = EnvelopeEchoBaselineFixture.payload(service, oneHugeIdentifier(),
                EnvelopeEchoBaselineFixture.controls("verbatim", TIGHT_CAP));
        Map<String, Object> hint = EnvelopeEchoBaselineFixture.expansionHint(payload);
        assertThat(hint).isNotNull();

        @SuppressWarnings("unchecked")
        Map<String, Object> patch = (Map<String, Object>) hint.get("suggestedPatch");
        @SuppressWarnings("unchecked")
        List<String> retained = (List<String>) patch.get("querySearched");
        assertThat(retained).as("this case must actually retain nothing, or the test is vacuous")
                .isNullOrEmpty();
        assertThat(String.valueOf(hint.get("expectedEffect")))
                .as("the message must not point at terms that are not there")
                .doesNotContain("re-issue with a single expansion term")
                .contains("withheld");
    }

    private static Map<String, Object> patchOf(RetrievalService service, String query, int cap) {
        Map<String, Object> payload = EnvelopeEchoBaselineFixture.payload(service, query,
                EnvelopeEchoBaselineFixture.controls("verbatim", cap));
        Map<String, Object> hint = EnvelopeEchoBaselineFixture.expansionHint(payload);
        assertThat(hint).as("the expansion hint must fire for this query").isNotNull();
        @SuppressWarnings("unchecked")
        Map<String, Object> patch = (Map<String, Object>) hint.get("suggestedPatch");
        return patch;
    }
}
