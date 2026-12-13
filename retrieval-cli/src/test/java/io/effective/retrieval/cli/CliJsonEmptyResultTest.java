package io.effective.retrieval.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.ResponseConfidenceCalculator;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.cluster.ClusterPacket;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 126 T008: collection commands with a query/subject that yields no results MUST:
 * <ul>
 *   <li>return exit code {@code 0}</li>
 *   <li>emit exactly one JSON document on stdout</li>
 *   <li>that document must contain an empty collection (not prose, not empty stream)</li>
 * </ul>
 *
 * <p>Commands covered: search, source-search, impact, traverse, list-clusters.
 */
class CliJsonEmptyResultTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    Path tempDir;

    // search with no results — empty data array
    @Test
    void searchWithEmptyResultsEmitsJsonWithEmptyDataArray() throws Exception {
        CliTestFixture.StubFacade emptyFacade = emptySearchFacade();

        CliTestFixture.Invocation inv = CliTestFixture.run(emptyFacade,
                "search", "xyzzy-no-results", "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        JsonNode tree = MAPPER.readTree(inv.stdout().strip());
        assertThat(tree.isObject()).isTrue();
        // 130 (contract invariant 1): an empty data array is omitted from the compact payload —
        // absent ≡ empty (FR-018). The output is still one structured JSON object (not prose), and
        // `data` is either absent or an empty array.
        JsonNode data = tree.get("data");
        assertThat(data == null || (data.isArray() && data.size() == 0))
                .as("data must be absent or an empty array (absent ≡ empty)")
                .isTrue();
    }

    // source-search with no results — empty hits array
    @Test
    void sourceSearchWithEmptyResultsEmitsJsonWithEmptyHitsArray() throws Exception {
        CliTestFixture.StubFacade facade = CliTestFixture.facade();

        // Use a tempDir that has no Java files — query won't match anything
        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "source-search", "xyzzy-no-results",
                "--project-root", tempDir.toString(),
                "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        JsonNode tree = MAPPER.readTree(inv.stdout().strip());
        assertThat(tree.isObject()).isTrue();
        // 130 (contract invariant 1): an empty hits array is omitted — absent ≡ empty (FR-018).
        JsonNode hits = tree.get("hits");
        assertThat(hits == null || (hits.isArray() && hits.size() == 0))
                .as("hits must be absent or an empty array (absent ≡ empty)")
                .isTrue();
    }

    // impact with empty impacted list
    @Test
    void impactWithEmptyImpactedListEmitsJsonWithEmptyImpactedArray() throws Exception {
        CliTestFixture.StubFacade facade = CliTestFixture.facade();

        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "impact", CliTestFixture.KNOWN_ARTIFACT_ID, "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        JsonNode tree = MAPPER.readTree(inv.stdout().strip());
        assertThat(tree.isObject()).isTrue();
        // 130 US2: impact now emits a compact Map payload, so an empty impacted array is omitted —
        // absent ≡ empty (FR-018 / contract invariant 1).
        JsonNode impacted = tree.get("impacted");
        assertThat(impacted == null || (impacted.isArray() && impacted.size() == 0))
                .as("impacted must be absent or an empty array (absent ≡ empty)")
                .isTrue();
    }

    // traverse with no paths found
    @Test
    void traverseWithNoPathsEmitsJsonWithEmptyPathsArray() throws Exception {
        CliTestFixture.StubFacade facade = CliTestFixture.facade();

        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "traverse", CliTestFixture.KNOWN_SOURCE_ID, "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        JsonNode tree = MAPPER.readTree(inv.stdout().strip());
        assertThat(tree.isObject()).isTrue();
        // 130 T036: traverse now emits the SAME compact Map payload as MCP (TraverseRenderer.toPayload):
        // a `data` array (renamed from the old record field `paths`), self-measured `responseSizeBytes`,
        // and Rule-1 null/empty omission. A no-paths result has an EMPTY `data` array, which Rule 1
        // OMITS entirely (absent ≡ empty per FR-018) — so neither `data` nor the old `paths` key appears.
        assertThat(tree.has("paths")).as("the old record field 'paths' is replaced by 'data'").isFalse();
        assertThat(tree.has("data")).as("an empty traverse 'data' array is omitted (absent ≡ empty)").isFalse();
        assertThat(tree.get("freshness")).as("the envelope still carries freshness").isNotNull();
        assertThat(tree.get("responseSizeBytes").asInt())
                .as("traverse self-reports the compacted byte size")
                .isGreaterThan(0);
    }

    // list-clusters when clustering is disabled — empty clusters list
    @Test
    void listClustersWithClusteringDisabledEmitsJsonWithEmptyClusters() throws Exception {
        CliTestFixture.StubFacade facade = CliTestFixture.facade();

        CliTestFixture.Invocation inv = CliTestFixture.run(facade, "list-clusters", "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        JsonNode tree = MAPPER.readTree(inv.stdout().strip());
        assertThat(tree.isObject()).isTrue();
        // 130 T036: list-clusters now emits the shared compact ClusterPacketRenderer.toPayload Map.
        // The not-indexed stub packet has an EMPTY `clusters` array AND a null `generation`, both of
        // which Rule 1 OMITS (absent ≡ empty/null, FR-018) — leaving only the populated
        // `responseConfidence` field. This is the compact "clustering disabled" shape.
        assertThat(tree.has("clusters")).as("an empty clusters array is omitted (absent ≡ empty)").isFalse();
        assertThat(tree.has("generation")).as("a null generation is omitted (absent ≡ null)").isFalse();
        assertThat(tree.get("responseConfidence").asText())
                .as("the envelope still carries its response confidence").isEqualTo("INFERRED");
    }

    // Helper: a facade that returns empty search results
    private static CliTestFixture.StubFacade emptySearchFacade() {
        return new CliTestFixture.StubFacade() {
            @Override
            public AgentNavigationResponse<RankedResult> searchForAgent(
                    String query, String kindFilter, String moduleFilter, RetrievalControls controls) {
                return new AgentNavigationResponse<>(
                        "gen-empty", List.of(), "0 result(s)",
                        List.of(), false, 32, null, List.of(),
                        ResponseConfidenceCalculator.fromRankedResults(List.of()));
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
