package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.CoordinateSource;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.ModuleSource;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.RangePrecision;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.ResponseConfidenceCalculator;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SourceLocation;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 093 (FR-003/FR-004 / TQ-006 T4/T5): the CLI {@code --explain}/{@code --rank-explanation}
 * flag opts into the per-row {@code rankExplanation} object, threaded INLINE at the CLI's real
 * {@code toPayload} call site (the CLI mirror of MCP's per-call {@code RenderControls}, feature 407).
 *
 * <p>Parity (T4) is the JSON contract: the CLI flag-on stdout must be byte-identical to the MCP
 * payload the response lambda builds — i.e. {@code ResponseJson.toJson(toPayload(resp, proj, true))}
 * ({@code SearchArtifactsRegistrationTest} proves MCP threads {@code true} into exactly that call). The default-off
 * golden (T1 via the CLI surface) and CONCISE+flag-on orthogonality (T5) are pinned here.
 */
class CliSearchRankExplanationTest {

    // --explain flag-on CLI JSON == MCP payload (toPayload with includeRankExplanation=true), FULL
    @Test
    void cliExplainFlagFullIsByteIdenticalToMcpFlagOnPayload() throws Exception {
        AgentNavigationResponse<RankedResult> response = buildSearchResponse();
        String mcpExpected = ResponseJson.toJson(
                SearchArtifactsTool.toPayload(response, DetailLevel.FULL, true));

        CliTestFixture.Invocation inv = CliTestFixture.run(facadeReturning(response),
                "search", "OrderService", "--detailLevel", "full", "--explain", "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        assertThat(inv.stdout().stripTrailing())
                .as("CLI --explain full JSON must equal the MCP flag-on payload")
                .isEqualTo(mcpExpected);
        assertThat(inv.stdout()).contains("rankExplanation");
    }

    // --rank-explanation alias behaves identically to --explain
    @Test
    void cliRankExplanationAliasMatchesExplainFlag() throws Exception {
        AgentNavigationResponse<RankedResult> response = buildSearchResponse();
        CliTestFixture.Invocation explain = CliTestFixture.run(facadeReturning(response),
                "search", "OrderService", "--explain", "--format", "json");
        CliTestFixture.Invocation alias = CliTestFixture.run(facadeReturning(response),
                "search", "OrderService", "--rank-explanation", "--format", "json");
        assertThat(alias.exitCode()).isEqualTo(0);
        assertThat(alias.stdout()).isEqualTo(explain.stdout());
        assertThat(alias.stdout()).contains("rankExplanation");
    }

    // default-OFF: no --explain ⇒ CLI JSON byte-identical to the pre-093 (flag-off) MCP payload, no key
    @Test
    void cliDefaultOffIsByteIdenticalToPre093Payload() throws Exception {
        AgentNavigationResponse<RankedResult> response = buildSearchResponse();
        String pre093 = ResponseJson.toJson(SearchArtifactsTool.toPayload(response, DetailLevel.FULL));

        CliTestFixture.Invocation inv = CliTestFixture.run(facadeReturning(response),
                "search", "OrderService", "--detailLevel", "full", "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        assertThat(inv.stdout().stripTrailing())
                .as("CLI default-off search JSON must be byte-identical to pre-093")
                .isEqualTo(pre093);
        assertThat(inv.stdout()).doesNotContain("rankExplanation");
    }

    // T5: CONCISE + --explain ⇒ the concise omissions stay omitted at the row level AND rankExplanation
    // appears (with its own matchedFields/matchedTokens under the explanation key — intended, Q1).
    @Test
    void cliConcisePlusExplainKeepsConciseOmissionsAndAddsRankExplanation() throws Exception {
        AgentNavigationResponse<RankedResult> response = buildSearchResponse();
        String mcpExpected = ResponseJson.toJson(
                SearchArtifactsTool.toPayload(response, DetailLevel.STANDARD, true));

        CliTestFixture.Invocation inv = CliTestFixture.run(facadeReturning(response),
                "search", "OrderService", "--detailLevel", "standard", "--explain", "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        String out = inv.stdout().stripTrailing();
        assertThat(out).as("CONCISE+flag-on parity").isEqualTo(mcpExpected);
        // The verbose data appears ONLY under the explanation key (rationale), not as a top-level row key.
        assertThat(out).contains("rankExplanation").contains("rationale");
        // The single matchedTokens occurrence is the nested one (no top-level concise matchedTokens key).
        assertThat(countOccurrences(out, "\"matchedTokens\"")).isEqualTo(1);
        assertThat(countOccurrences(out, "\"explanation\"")).isZero();
    }

    // a bare --explain flag parses (valueless flag, exit 0)
    @Test
    void cliAcceptsBareExplainFlag() throws Exception {
        CliTestFixture.Invocation inv = CliTestFixture.run(facadeReturning(buildSearchResponse()),
                "search", "OrderService", "--explain", "--format", "json");
        assertThat(inv.exitCode()).isEqualTo(0);
    }

    // --- helpers ---

    private static int countOccurrences(String haystack, String needle) {
        int count = 0;
        int i = 0;
        while ((i = haystack.indexOf(needle, i)) >= 0) {
            count++;
            i += needle.length();
        }
        return count;
    }

    private static AgentNavigationResponse<RankedResult> buildSearchResponse() {
        SourceLocation loc = new SourceLocation(
                "src/main/java/com/example/OrderService.java", 1, 50,
                RangePrecision.ARTIFACT_RANGE, CoordinateSource.PRIMARY_EVIDENCE);
        RankedResult r = new RankedResult(
                CliTestFixture.KNOWN_ARTIFACT_ID, CliTestFixture.KNOWN_ARTIFACT_ID,
                "OrderService", "com.example.OrderService",
                MatchPhase.EXACT, 1, 0.95,
                List.of("qualifiedName", "name"),
                "src/main/java/com/example/OrderService.java:L1-L50",
                true, "Exact qualified-name match", Confidence.EXACT, List.of("orderservice"),
                "java.class", "api", ModuleSource.DECLARED, loc);
        return new AgentNavigationResponse<>(
                "gen-093-cli", List.of(r), "1 result(s)",
                List.of(CliTestFixture.KNOWN_ARTIFACT_ID), false, 512, null, List.of(),
                ResponseConfidenceCalculator.fromRankedResults(List.of(r)));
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
