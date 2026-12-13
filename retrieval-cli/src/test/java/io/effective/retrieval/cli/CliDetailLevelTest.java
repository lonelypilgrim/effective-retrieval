package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.ResponseConfidenceCalculator;
import io.effective.retrieval.core.api.model.RetrievalControls;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 179 (T044 / US5 / FR-038): CLI {@code --detailLevel} migration.
 *
 * <ul>
 *   <li>{@code --detailLevel} parses (summary/standard/full), default STANDARD (compact) when absent.</li>
 *   <li>{@code --projection} is NO LONGER recognized (pre-public waiver, no alias) — a leftover
 *       {@code --projection full} flag is rejected by feature434's command-specific validation.
 *       The previously ignored spelling is not an alias.</li>
 *   <li>The CLI exposes NO result handle (FR-029): the search JSON carries no {@code resultHandle}
 *       and there is no {@code read_cached_result} CLI command.</li>
 * </ul>
 */
class CliDetailLevelTest {

    private static final List<String> PRESENTATION_KEYS =
            List.of("matchedFields", "explanation", "matchedTokens");

    @Test
    void detailLevelFullSurfacesPresentationKeys() {
        CliTestFixture.Invocation inv = CliTestFixture.run(richFacade(),
                "search", "OrderService", "--detailLevel", "full", "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        for (String key : PRESENTATION_KEYS) {
            assertThat(inv.stdout()).as("--detailLevel full must surface " + key).contains(key);
        }
    }

    @Test
    void defaultStandardOmitsPresentationKeys() {
        CliTestFixture.Invocation inv = CliTestFixture.run(richFacade(),
                "search", "OrderService", "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        for (String key : PRESENTATION_KEYS) {
            assertThat(inv.stdout()).as("default STANDARD must omit " + key).doesNotContain(key);
        }
    }

    @Test
    void legacyProjectionFlagIsRejectedBeforeSearch() throws Exception {
        CliOptionProbe probe = new CliOptionProbe();
        probe.accepted("searchForAgent", "search", "OrderService", "--format", "json");
        probe.rejected("Unknown option: --projection (command: search)",
                "search", "OrderService", "--projection", "full", "--format", "json");
    }

    @Test
    void unknownDetailLevelReturnsUsageExit() {
        CliTestFixture.Invocation inv = CliTestFixture.run(richFacade(),
                "search", "OrderService", "--detailLevel", "verbose", "--format", "json");
        assertThat(inv.exitCode()).isEqualTo(2);
    }

    @Test
    void cliSearchOutputExposesNoResultHandle() {
        CliTestFixture.Invocation inv = CliTestFixture.run(richFacade(),
                "search", "OrderService", "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        assertThat(inv.stdout()).doesNotContain("resultHandle");
        assertThat(inv.stdout()).doesNotContain("read_cached_result");
    }

    // ====== fixtures ======

    private static CliTestFixture.StubFacade richFacade() {
        RankedResult r1 = new RankedResult(
                CliTestFixture.KNOWN_ARTIFACT_ID, CliTestFixture.KNOWN_ARTIFACT_ID,
                "OrderService", "com.example.OrderService",
                MatchPhase.EXACT, 1, 0.95,
                List.of("qualifiedName", "name"),
                "src/main/java/com/example/OrderService.java:L1-L50",
                true, "Exact qualified-name match", Confidence.EXACT,
                List.of("OrderService", "Order"));
        AgentNavigationResponse<RankedResult> response = new AgentNavigationResponse<>(
                "gen-cli-detaillevel-1", List.of(r1), "1 result(s)",
                List.of(r1.artifactId()), false, 256, null, List.of(),
                ResponseConfidenceCalculator.fromRankedResults(List.of(r1)));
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
