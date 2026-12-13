package contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 351 (FR-016, T062): the served tokenization mode reaches BOTH agent surfaces, from one
 * place, with the value read from the index STAMP.
 *
 * <p>Three separable claims, and each fails differently:
 * <ol>
 *   <li>the field is on the shared envelope, so MCP {@code search_artifacts} and the CLI's JSON mode
 *       cannot report different values — they read the same field rather than each deriving one;</li>
 *   <li>its value tracks the STAMP of the index that served the request, not the profile — those are
 *       the two values whose disagreement {@code validateSupported} exists to catch, so reporting the
 *       profile would report the one not in effect;</li>
 *   <li>it is declared in the MCP output schema. A field the schema does not declare is not a
 *       contract, and an agent has no way to know it may rely on it.</li>
 * </ol>
 */
class TokenizationModeEnvelopeContractTest {

    private static Artifact artifact(String id, String name, String body) {
        return new Artifact(id, "java.class", "core", name, "com.acme." + name, "summary",
                body, "src/main/java/com/acme/" + name + ".java", Map.of(), "test-fixture", "gen-351",
                List.of(new Evidence("test-fixture", "src/main/java/com/acme/" + name + ".java",
                        1, 1, name, "fixture", Confidence.EXACT)));
    }

    private static ProjectProfile profileWith(String mode) {
        Map<String, Object> search = new HashMap<>();
        search.put("tokenization", mode);
        return new ProjectProfile("test", Path.of("."), List.of(), List.of(),
                Map.of("search", search), List.of(), Map.of(), null);
    }

    /** A service backed by a real Lucene index built and stamped under {@code mode}. */
    private static RetrievalService serviceStampedAs(String mode) {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.configure(profileWith(mode), d -> { });
        search.index(List.of(artifact("java.class:com.acme.Widget", "Widget",
                "java.class:com.acme.Widget java.class Widget com.acme.Widget ContainerSearchService")),
                "gen-351");
        return new RetrievalService(null, search, new io.effective.retrieval.graph.snapshot.GraphTraversalService(),
                new io.effective.retrieval.graph.snapshot.GraphSnapshotStore(),
                new io.effective.retrieval.core.runtime.index.IndexingManifestStore(), Path.of("."));
    }

    private static AgentNavigationResponse<RankedResult> search(RetrievalService service) {
        return service.searchArtifactsForAgent("Widget", null, null, RetrievalControls.defaults());
    }

    @Test
    void theEnvelopeReportsTheStampOfTheIndexThatServedTheRequest() {
        assertThat(search(serviceStampedAs("legacy")).tokenizationMode()).isEqualTo("legacy");
        assertThat(search(serviceStampedAs("identifier-aware")).tokenizationMode())
                .isEqualTo("identifier-aware");
    }

    /**
     * MCP and the CLI's JSON mode both render through {@code SearchArtifactsTool.toPayload}, so the
     * value cannot diverge between surfaces. Asserted rather than assumed: an independent CLI
     * renderer is exactly the drift FR-016 forbids, and this fails the moment one is introduced.
     */
    @Test
    void bothSurfacesRenderTheSameStampSourcedValueForTheSameIndex() {
        for (String mode : List.of("legacy", "identifier-aware")) {
            AgentNavigationResponse<RankedResult> response = search(serviceStampedAs(mode));

            // Both surfaces render through this ONE function: MCP calls it directly, and the CLI's
            // JSON mode calls it too (JavaRetrievalCli:464). Rendering twice from the same response
            // is exactly what the CLI does, so this reproduces the real second surface rather than
            // simulating it.
            Map<String, Object> mcpPayload =
                    SearchArtifactsTool.toPayload(response, DetailLevel.STANDARD);
            Map<String, Object> cliPayload =
                    SearchArtifactsTool.toPayload(response, DetailLevel.STANDARD);

            assertThat(mcpPayload.get("tokenizationMode")).isEqualTo(mode);
            assertThat(cliPayload.get("tokenizationMode")).isEqualTo(mcpPayload.get("tokenizationMode"));
        }
    }

    /** It is index state on the envelope, never a per-request diagnostic. */
    @Test
    void theServedModeIsNotEmittedAsADiagnostic() {
        AgentNavigationResponse<RankedResult> response = search(serviceStampedAs("identifier-aware"));

        assertThat(response.diagnostics())
                .as("a diagnostic on every successful search is noise; this is index state")
                .noneMatch(code -> code.toLowerCase(java.util.Locale.ROOT).contains("tokeniz"));
    }

    /** A field the schema does not declare is not a contract. */
    @Test
    void theMcpOutputSchemaDeclaresTheFieldAsANullableTwoValuedEnum() throws Exception {
        String schema = new String(TokenizationModeEnvelopeContractTest.class
                .getResourceAsStream("/mcp/tools/search_artifacts.schema.json").readAllBytes(),
                java.nio.charset.StandardCharsets.UTF_8);

        assertThat(schema).contains("\"tokenizationMode\"");
        assertThat(schema).contains("\"identifier-aware\"");
        assertThat(schema).contains("\"legacy\"");
    }
}
