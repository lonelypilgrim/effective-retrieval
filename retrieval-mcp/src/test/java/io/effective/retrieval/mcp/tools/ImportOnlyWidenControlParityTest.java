package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.mcp.McpEntrypointFixture;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.McpServerMain;
import io.effective.retrieval.mcp.render.ImpactRenderer;
import io.effective.retrieval.mcp.render.ResponseFormat;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Feature 490 (T027, FR-013a), the served legs of {@code includeImportOnly} on {@code impact}, as feature 343
 * asserts its widens: the schema declares it, the allow-list carries it, a live call is not rejected, and the
 * handle threads it into the controls. The CLI leg is {@code ImportOnlyCliFlagTest}; the MCP-vs-CLI rows on a
 * real index are {@code ReferencesTypeImpactParityTest}, both in retrieval-cli.
 */
class ImportOnlyWidenControlParityTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void theSchemaDeclaresTheKeyAsABooleanDefaultingFalseAndSaysWhatItAdmits() throws Exception {
        JsonNode property = schema().path("inputSchema").path("properties").path("includeImportOnly");

        assertThat(property.path("type").asText()).isEqualTo("boolean");
        assertThat(property.path("default").isBoolean()).isTrue();
        assertThat(property.path("default").asBoolean()).isFalse();
        assertThat(property.path("description").asText())
                .contains("DEFAULT false", "importOnly", "references_type", "CLI: --include-import-only");
    }

    @Test
    void theOutputSchemaDocumentsLinkSites() throws Exception {
        assertThat(schema().toString()).contains("linkSites");
    }

    @Test
    void impactAllowListsTheKey() {
        assertThat(McpServerMain.allowedKeysFor("impact")).contains("includeImportOnly");
    }

    @ParameterizedTest(name = "not allow-listed on {0}")
    @ValueSource(strings = {"search_artifacts", "traverse", "explain_related", "assemble_fix_context"})
    void otherToolsDoNotAllowListIt(String tool) {
        assertThat(McpServerMain.allowedKeysFor(tool)).doesNotContain("includeImportOnly");
    }

    @Test
    void aLiveCallSettingTheKeyIsNotRejected() throws Exception {
        JsonNode response = call("{\"artifactId\":\"java.class:x\",\"includeImportOnly\":true}");

        assertThat(response.path("error").textValue()).isNotEqualTo("invalid_parameters");
    }

    @ParameterizedTest(name = "includeImportOnly={0}")
    @ValueSource(booleans = {false, true})
    void theHandleThreadsTheKeyIntoTheControls(boolean value) {
        CapturingRetrievalService service = new CapturingRetrievalService();
        new ImpactTool(new McpRetrievalFacade(service))
                .handle(Map.of("artifactId", "java.class:x", "includeImportOnly", value));

        assertThat(service.lastQuery.controls().includeImportOnly()).isEqualTo(value);
    }

    @Test
    void omittingTheKeyYieldsFalse() {
        CapturingRetrievalService service = new CapturingRetrievalService();
        new ImpactTool(new McpRetrievalFacade(service)).handle(Map.of("artifactId", "java.class:x"));

        assertThat(service.lastQuery.controls().includeImportOnly()).isFalse();
    }

    @Test
    void aRowCarriesLinkSitesOnlyWhenItsHopHasThem() {
        ImpactHop sited = new ImpactHop("java.field:p.U#t", "java.field", "t", 1, "references_type", null,
                Confidence.EXACT, null, List.of("field", "import-used"));
        ImpactHop plain = new ImpactHop("java.method:p.C#use()", "java.method", "use", 1, "calls", null,
                Confidence.EXACT);
        ImpactResult result = new ImpactResult("java.class:p.T", List.of(sited, plain),
                GenerationFreshnessState.CURRENT, null, List.of());

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) ImpactTool.toPayload(result).get("impacted");
        assertThat(rows.get(0)).containsEntry("linkSites", List.of("field", "import-used"));
        assertThat(rows.get(1)).doesNotContainKey("linkSites");
        assertThat(new ImpactRenderer(ResponseFormat.PLAIN).render(result))
                .contains("- sites: field, import-used\n")
                .containsOnlyOnce("- sites:");
    }

    private static final class CapturingRetrievalService
            extends io.effective.retrieval.core.runtime.service.RetrievalService {
        private ImpactQuery lastQuery;

        @Override
        public ImpactResult impact(ImpactQuery query) {
            lastQuery = query;
            return new ImpactResult("java.class:x", List.of(), GenerationFreshnessState.CURRENT, null, List.of());
        }
    }

    private static JsonNode schema() throws Exception {
        try (InputStream in = ImportOnlyWidenControlParityTest.class.getClassLoader()
                .getResourceAsStream("mcp/tools/impact.schema.json")) {
            assertThat(in).isNotNull();
            return MAPPER.readTree(in);
        }
    }

    private static JsonNode call(String argumentsJson) throws Exception {
        JsonNode response = McpEntrypointFixture.responses(McpEntrypointFixture.invoke(
                McpServerMain.gatewayForTier(true),
                McpEntrypointFixture.frame(
                        "{\"jsonrpc\":\"2.0\",\"id\":\"t\",\"method\":\"tools/call\",\"params\":{\"name\":\"impact\","
                                + "\"arguments\":" + argumentsJson + "}}")).stdout()).get(0);
        return McpEntrypointFixture.toolCallContent(response);
    }
}
