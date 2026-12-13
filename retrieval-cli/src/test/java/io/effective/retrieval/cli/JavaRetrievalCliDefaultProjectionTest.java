package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.ResponseConfidenceCalculator;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import io.effective.retrieval.core.api.model.DetailLevel;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 128 (T003 / FR-001, FR-002, FR-003): CLI {@code search} resolves a missing
 * {@code --projection} to compact (CONCISE) by default, matching the MCP default.
 *
 * <p>Assertions:
 * <ul>
 *   <li>(a) No {@code --projection} flag → compact output: {@code matchedFields},
 *       {@code explanation}, {@code matchedTokens} absent from data entries.</li>
 *   <li>(b) {@code --projection full} → presentation-heavy fields present.</li>
 *   <li>(c) {@code --projection concise} → compact (same as default).</li>
 *   <li>(d) Unknown projection value → USAGE exit (exit code 2).</li>
 *   <li>(e) Default CLI output is byte-identical to {@code toPayload(response, CONCISE)}.</li>
 * </ul>
 */
class JavaRetrievalCliDefaultProjectionTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** The three per-entry keys omitted in compact/concise mode. */
    private static final List<String> CONCISE_OMITTED_KEYS =
            List.of("matchedFields", "explanation", "matchedTokens");

    /**
     * Load-bearing fields always present regardless of projection. 130: {@code artifactId} (==id)
     * and the flat {@code sourceLocation} string are dropped; {@code qualifiedName} is conditional
     * (omitted when == id-suffix, Rule 2a) so it is no longer load-bearing.
     */
    private static final List<String> LOAD_BEARING_KEYS =
            List.of("id", "name", "rank", "score",
                    "matchPhase", "evidenceAvailable", "confidence");

    // (a) No --projection → compact: three keys absent, all load-bearing keys present
    @Test
    void noProjectionFlagYieldsCompactOutput() throws Exception {
        CliTestFixture.StubFacade facade = richFacade();

        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "search", "OrderService", "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        JsonNode tree = MAPPER.readTree(inv.stdout().strip());
        JsonNode data = tree.get("data");
        assertThat(data).isNotNull();
        assertThat(data.isArray()).isTrue();
        assertThat(data.size()).isGreaterThan(0);

        JsonNode entry = data.get(0);
        // Three presentation keys must be ABSENT (key-absent, not null)
        for (String key : CONCISE_OMITTED_KEYS) {
            assertThat(entry.has(key))
                    .as("default (no --projection) CLI output must omit '%s' (key-absent)", key)
                    .isFalse();
        }
        // All load-bearing keys must be PRESENT
        for (String key : LOAD_BEARING_KEYS) {
            assertThat(entry.has(key))
                    .as("default CLI output must retain load-bearing field '%s'", key)
                    .isTrue();
        }
    }

    // (b) --projection full → presentation-heavy fields present in every entry
    @Test
    void explicitFullProjectionIncludesPresentationFields() throws Exception {
        CliTestFixture.StubFacade facade = richFacade();

        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "search", "OrderService", "--detailLevel", "full", "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        JsonNode tree = MAPPER.readTree(inv.stdout().strip());
        JsonNode data = tree.get("data");
        assertThat(data.isArray()).isTrue();
        assertThat(data.size()).isGreaterThan(0);

        JsonNode entry = data.get(0);
        for (String key : CONCISE_OMITTED_KEYS) {
            assertThat(entry.has(key))
                    .as("--projection full CLI output must include '%s'", key)
                    .isTrue();
        }
    }

    // (c) --projection concise → compact (same behavior as default)
    @Test
    void explicitConciseProjectionOmitsPresentationFields() throws Exception {
        CliTestFixture.StubFacade facade = richFacade();

        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "search", "OrderService", "--detailLevel", "standard", "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        JsonNode tree = MAPPER.readTree(inv.stdout().strip());
        JsonNode data = tree.get("data");
        assertThat(data.isArray()).isTrue();
        assertThat(data.size()).isGreaterThan(0);

        JsonNode entry = data.get(0);
        for (String key : CONCISE_OMITTED_KEYS) {
            assertThat(entry.has(key))
                    .as("--projection concise CLI output must omit '%s'", key)
                    .isFalse();
        }
    }

    // Default and explicit concise are byte-identical
    @Test
    void defaultAndExplicitConciseProduceByteIdenticalOutput() {
        CliTestFixture.StubFacade facade = richFacade();

        CliTestFixture.Invocation defaultInv = CliTestFixture.run(facade,
                "search", "OrderService", "--format", "json");
        CliTestFixture.Invocation conciseInv = CliTestFixture.run(facade,
                "search", "OrderService", "--detailLevel", "standard", "--format", "json");

        assertThat(defaultInv.exitCode()).isEqualTo(0);
        assertThat(conciseInv.exitCode()).isEqualTo(0);
        assertThat(defaultInv.stdout().stripTrailing())
                .as("default (no --projection) and explicit --projection concise must be byte-identical")
                .isEqualTo(conciseInv.stdout().stripTrailing());
    }

    // (d) Unknown projection → USAGE exit (exit code 2)
    @Test
    void unknownProjectionValueReturnsUsageExit() {
        CliTestFixture.StubFacade facade = richFacade();

        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "search", "OrderService", "--detailLevel", "verbose", "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(2);
    }

    // (e) Default CLI output bytes == toPayload(response, CONCISE) serialized bytes
    @Test
    void defaultCliOutputIsByteIdenticalToMcpToPayloadWithConcise() throws Exception {
        AgentNavigationResponse<RankedResult> response = buildRichResponse();
        CliTestFixture.StubFacade facade = facadeReturning(response);

        // CLI default (no --projection)
        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "search", "OrderService", "--format", "json");
        assertThat(inv.exitCode()).isEqualTo(0);
        String cliActual = inv.stdout().stripTrailing();

        // MCP toPayload with CONCISE, compacted through the shared ResponseJson choke point so the
        // expected bytes match the production wrapToolCallResult path (130).
        String mcpExpected = ResponseJson.toJson(
                SearchArtifactsTool.toPayload(response, DetailLevel.STANDARD));

        assertThat(cliActual)
                .as("default CLI search JSON must be byte-identical to toPayload(response, CONCISE)")
                .isEqualTo(mcpExpected);
    }

    // Compact default does NOT change result ordering vs explicit full
    @Test
    void defaultCompactAndExplicitFullShareIdenticalOrderedIdsRanksScores() throws Exception {
        AgentNavigationResponse<RankedResult> response = buildRichResponse();
        CliTestFixture.StubFacade facade = facadeReturning(response);

        CliTestFixture.Invocation defaultInv = CliTestFixture.run(facade,
                "search", "OrderService", "--format", "json");
        CliTestFixture.Invocation fullInv = CliTestFixture.run(facade,
                "search", "OrderService", "--detailLevel", "full", "--format", "json");

        assertThat(defaultInv.exitCode()).isEqualTo(0);
        assertThat(fullInv.exitCode()).isEqualTo(0);

        JsonNode defaultData = MAPPER.readTree(defaultInv.stdout().strip()).get("data");
        JsonNode fullData = MAPPER.readTree(fullInv.stdout().strip()).get("data");

        assertThat(defaultData.size()).isEqualTo(fullData.size());
        for (int i = 0; i < defaultData.size(); i++) {
            assertThat(defaultData.get(i).get("id").asText())
                    .as("id at position %d must be identical", i)
                    .isEqualTo(fullData.get(i).get("id").asText());
            assertThat(defaultData.get(i).get("rank").asInt())
                    .as("rank at position %d must be identical", i)
                    .isEqualTo(fullData.get(i).get("rank").asInt());
            assertThat(defaultData.get(i).get("score").asDouble())
                    .as("score at position %d must be identical", i)
                    .isEqualTo(fullData.get(i).get("score").asDouble());
        }
    }

    // ====== helpers ======

    private static AgentNavigationResponse<RankedResult> buildRichResponse() {
        // 130: supply non-empty matchedTokens so the FULL projection genuinely populates all three
        // presentation fields — under the absent ≡ empty contract an empty list would be omitted.
        RankedResult r1 = new RankedResult(
                CliTestFixture.KNOWN_ARTIFACT_ID, CliTestFixture.KNOWN_ARTIFACT_ID,
                "OrderService", "com.example.OrderService",
                MatchPhase.EXACT, 1, 0.95,
                List.of("qualifiedName", "name"),
                "src/main/java/com/example/OrderService.java:L1-L50",
                true, "Exact qualified-name match", Confidence.EXACT,
                List.of("OrderService", "Order"));
        RankedResult r2 = new RankedResult(
                "java.class:com.example.OrderDao", "java.class:com.example.OrderDao",
                "OrderDao", "com.example.OrderDao",
                MatchPhase.EXACT, 2, 0.80,
                List.of("name"),
                "src/main/java/com/example/OrderDao.java:L1-L30",
                true, "Name match", Confidence.HEURISTIC);
        return new AgentNavigationResponse<>(
                "gen-cli-default-1", List.of(r1, r2), "2 result(s)",
                List.of(r1.artifactId(), r2.artifactId()), false, 512, null, List.of(),
                ResponseConfidenceCalculator.fromRankedResults(List.of(r1, r2)));
    }

    private static CliTestFixture.StubFacade richFacade() {
        return facadeReturning(buildRichResponse());
    }

    private static CliTestFixture.StubFacade facadeReturning(AgentNavigationResponse<RankedResult> response) {
        return new CliTestFixture.StubFacade() {
            @Override
            public AgentNavigationResponse<RankedResult> searchForAgent(
                    String query, String kindFilter, String moduleFilter, RetrievalControls controls) {
                return response;
            }

            @Override
            public AgentNavigationResponse<RankedResult> searchForAgent(
                    String query, String kindFilter, String moduleFilter,
                    RetrievalControls controls, String cursor) {
                return response;
            }

            @Override
            public AgentNavigationResponse<RankedResult> searchForAgent(
                    String query, String kindFilter, String moduleFilter,
                    RetrievalControls controls, String cursor, boolean invalidTestScope) {
                return response;
            }
        };
    }
}
