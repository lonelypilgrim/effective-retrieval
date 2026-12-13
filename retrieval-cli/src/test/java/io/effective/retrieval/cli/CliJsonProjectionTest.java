package io.effective.retrieval.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.ResponseConfidenceCalculator;
import io.effective.retrieval.core.api.model.RetrievalControls;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 126 T014: projection key-absence parity with MCP (C4).
 *
 * <p>With {@code --projection concise}, CLI search JSON MUST OMIT the keys
 * {@code matchedFields}, {@code explanation}, {@code matchedTokens} from each result entry
 * (absent, not null). With {@code --projection full} those keys MUST be present.
 * The omitted-key set must be identical to MCP concise output.
 */
class CliJsonProjectionTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** The three keys that CONCISE omits. */
    private static final List<String> CONCISE_OMITTED_KEYS = List.of("matchedFields", "explanation", "matchedTokens");

    // Full projection: all three keys must be PRESENT in each data entry
    @Test
    void fullProjectionIncludesMatchedFieldsExplanationMatchedTokens() throws Exception {
        CliTestFixture.StubFacade facade = facadeWithRichResult();

        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "search", "OrderService", "--detailLevel", "full", "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        JsonNode tree = MAPPER.readTree(inv.stdout().strip());
        JsonNode data = tree.get("data");
        assertThat(data.isArray()).isTrue();
        assertThat(data.size()).isGreaterThan(0);

        JsonNode firstEntry = data.get(0);
        for (String key : CONCISE_OMITTED_KEYS) {
            assertThat(firstEntry.has(key))
                    .as("full projection: key '%s' must be present in data entry", key)
                    .isTrue();
        }
    }

    // Concise projection: all three keys must be ABSENT from each data entry
    @Test
    void conciseProjectionOmitsMatchedFieldsExplanationMatchedTokens() throws Exception {
        CliTestFixture.StubFacade facade = facadeWithRichResult();

        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "search", "OrderService", "--detailLevel", "standard", "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        JsonNode tree = MAPPER.readTree(inv.stdout().strip());
        JsonNode data = tree.get("data");
        assertThat(data.isArray()).isTrue();
        assertThat(data.size()).isGreaterThan(0);

        JsonNode firstEntry = data.get(0);
        for (String key : CONCISE_OMITTED_KEYS) {
            assertThat(firstEntry.has(key))
                    .as("concise projection: key '%s' must be ABSENT (not null) from data entry", key)
                    .isFalse();
        }
    }

    // Concise omitted-key set matches MCP concise exactly: same keys absent, same keys present
    @Test
    void conciseProjectionOmittedKeySetMatchesMcpConciseExactly() throws Exception {
        CliTestFixture.StubFacade facade = facadeWithRichResult();

        // CLI concise
        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "search", "OrderService", "--detailLevel", "standard", "--format", "json");
        assertThat(inv.exitCode()).isEqualTo(0);
        JsonNode cliEntry = MAPPER.readTree(inv.stdout().strip()).get("data").get(0);

        // CLI full (for comparison)
        CliTestFixture.Invocation fullInv = CliTestFixture.run(facade,
                "search", "OrderService", "--detailLevel", "full", "--format", "json");
        JsonNode fullEntry = MAPPER.readTree(fullInv.stdout().strip()).get("data").get(0);

        // All keys present in full but absent in concise must be exactly CONCISE_OMITTED_KEYS
        for (String key : CONCISE_OMITTED_KEYS) {
            assertThat(fullEntry.has(key))
                    .as("full entry must have key '%s'", key).isTrue();
            assertThat(cliEntry.has(key))
                    .as("concise entry must NOT have key '%s'", key).isFalse();
        }

        // No other keys should be missing from concise that are in full
        fullEntry.fieldNames().forEachRemaining(key -> {
            if (!CONCISE_OMITTED_KEYS.contains(key)) {
                assertThat(cliEntry.has(key))
                        .as("concise entry should have non-concise-omitted key '%s'", key)
                        .isTrue();
            }
        });
    }

    // A stub facade returning a result with non-empty matchedFields/explanation/matchedTokens
    private static CliTestFixture.StubFacade facadeWithRichResult() {
        return new CliTestFixture.StubFacade() {
            @Override
            public AgentNavigationResponse<RankedResult> searchForAgent(
                    String query, String kindFilter, String moduleFilter, RetrievalControls controls) {
                // 130: supply non-empty matchedTokens (13-arg) so FULL genuinely carries all three
                // presentation fields — under the absent ≡ empty contract an empty list is omitted.
                RankedResult r = new RankedResult(
                        CliTestFixture.KNOWN_ARTIFACT_ID, CliTestFixture.KNOWN_ARTIFACT_ID,
                        "OrderService", "com.example.OrderService",
                        MatchPhase.EXACT, 1, 0.95,
                        List.of("qualifiedName", "name"),
                        "src/main/java/com/example/OrderService.java:L1-L50",
                        true, "Exact qualified-name match", Confidence.EXACT,
                        List.of("OrderService", "Order"));
                return new AgentNavigationResponse<>(
                        "gen-proj-1", List.of(r), "1 result(s)",
                        List.of(CliTestFixture.KNOWN_ARTIFACT_ID), false, 512, null, List.of(),
                        ResponseConfidenceCalculator.fromRankedResults(List.of(r)));
            }

            @Override
            public AgentNavigationResponse<RankedResult> searchForAgent(
                    String query, String kindFilter, String moduleFilter,
                    RetrievalControls controls, String cursor) {
                return searchForAgent(query, kindFilter, moduleFilter, controls);
            }

            @Override
            public AgentNavigationResponse<RankedResult> searchForAgent(
                    String query, String kindFilter, String moduleFilter,
                    RetrievalControls controls, String cursor, boolean invalidTestScope) {
                return searchForAgent(query, kindFilter, moduleFilter, controls);
            }
        };
    }
}
