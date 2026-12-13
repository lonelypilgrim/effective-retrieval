package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.mcp.McpEntrypointFixture;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.McpServerMain;
import java.io.InputStream;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Feature 343, SC-007 / FR-009 — the FOUR served legs, on BOTH flagship tools.
 *
 * <p>The legs, and why each needs its own assertion:
 *
 * <ol>
 *   <li><b>the tool's {@code inputSchema} declares the key</b> — otherwise an agent cannot discover it;</li>
 *   <li><b>{@code CENTRAL_ALLOWED_KEYS} lists it FOR THAT TOOL</b> — this is the leg that is invisible in a
 *       schema test and fatal at runtime. A key omitted here fails the call with {@code invalid_parameters}
 *       BEFORE the tool is reached, so the omission reads as a tool bug. Features 310 and 311 both hit it;</li>
 *   <li><b>the tool handle parses it</b> — otherwise it is accepted and ignored;</li>
 *   <li>the CLI command's own parser reads it — asserted in {@code CallsFacetCliWidenFlagsTest}, in the CLI
 *       module where those parsers live.</li>
 * </ol>
 *
 * <p>Leg 4 is TWO commands, not one: SC-007 was tightened on 2026-08-15 because the earlier wording named
 * both MCP tools but only one CLI surface, so a search-only or impact-only wire would have passed while
 * failing MCP/CLI parity.
 *
 * <p>The live-call cells below are what a schema-only test cannot replace: they exercise the same dispatch
 * chokepoint a real client hits.
 */
class CallsFacetWidenControlsParityTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    // ---- leg 1: the tool schemas -----------------------------------------------------------------

    @ParameterizedTest(name = "leg 1 — {0} declares {1} as boolean default false")
    @CsvSource({
            "impact.schema.json, includeMentions",
            "impact.schema.json, includeMay",
            "search_artifacts.schema.json, includeMentions",
            "search_artifacts.schema.json, includeMay"})
    void schemaDeclaresTheKeyWithAFalseDefault(String schemaFile, String key) throws Exception {
        JsonNode property = schema(schemaFile).path("inputSchema").path("properties").path(key);

        assertThat(property.isMissingNode())
                .as("%s must declare %s", schemaFile, key).isFalse();
        assertThat(property.path("type").asText()).isEqualTo("boolean");
        assertThat(property.path("default").isBoolean()).isTrue();
        assertThat(property.path("default").asBoolean())
                .as("the SERVED default is the contract; the graphExpand record-vs-schema split must not "
                        + "be recreated")
                .isFalse();
    }

    @ParameterizedTest(name = "RC-006 — {0}/{1} description tells an agent all three things")
    @CsvSource({
            "impact.schema.json, includeMentions",
            "impact.schema.json, includeMay",
            "search_artifacts.schema.json, includeMentions",
            "search_artifacts.schema.json, includeMay"})
    void descriptionStatesDefaultWhatTrueAddsAndWhatItDoesNot(String schemaFile, String key)
            throws Exception {
        String description = schema(schemaFile).path("inputSchema").path("properties").path(key)
                .path("description").asText();

        // (i) the default, (ii) what true adds, (iii) what it does NOT do. The controls ARE the
        // agent-navigation affordance for "show me what the default dropped", so an agent must be able to
        // act on them from the description alone, without reading source.
        assertThat(description).contains("DEFAULT false");
        assertThat(description).contains("ADDS");
        assertThat(description).contains("does NOT");
        assertThat(description).contains("UNLABELLED");
        if ("includeMay".equals(key)) {
            // The specific misreading the description must actively prevent: ROADMAP #170's motivating
            // 53-candidate fan-out comes from `overrides` edges walked at query time, not from `calls`
            // fields, so no setting of this flag changes it.
            assertThat(description).contains("overrides");
            assertThat(description).contains("PolymorphicCallerUnion");
        } else {
            assertThat(description).contains("method-ref");
        }
    }

    // ---- leg 2: CENTRAL_ALLOWED_KEYS, per tool ---------------------------------------------------

    @ParameterizedTest(name = "leg 2 — {0} allow-lists both widen controls")
    @ValueSource(strings = {"impact", "search_artifacts"})
    void allowListCarriesBothKeysForThatTool(String tool) {
        assertThat(McpServerMain.allowedKeysFor(tool))
                .as("each tool has its OWN allow-list; wiring one and not the other is the SC-007 gap")
                .contains("includeMentions", "includeMay");
    }

    @ParameterizedTest(name = "the widens are NOT allow-listed on {0}")
    @ValueSource(strings = {"explain_related", "assemble_fix_context", "traverse"})
    void widensAreNotAllowListedOnNonFlagshipTools(String tool) {
        // FR-008: explain_related ECHOES the two keys and never filters, so it needs no widen control —
        // and its allow-list must stay unchanged rather than being widened "for symmetry". The other two
        // are named because they are the tools most likely to acquire the keys by copy-paste.
        assertThat(McpServerMain.allowedKeysFor(tool))
                .doesNotContain("includeMentions", "includeMay");
    }

    // ---- leg 2/3 live: the call is not rejected before the tool runs ------------------------------

    @ParameterizedTest(name = "live — {0} accepts {1}")
    @CsvSource({
            "impact, includeMentions",
            "impact, includeMay",
            "search_artifacts, includeMentions",
            "search_artifacts, includeMay"})
    void liveCallSettingTheKeyIsNotRejectedAsInvalidParameters(String tool, String key) throws Exception {
        String args = "impact".equals(tool)
                ? "{\"artifactId\":\"java.method:x\",\"" + key + "\":true}"
                : "{\"query\":\"order\",\"" + key + "\":true}";

        JsonNode response = call(tool, args);

        assertThat(response.path("error").textValue())
                .as("the feature-311 trap: an allow-list omission fails the call BEFORE the tool is "
                        + "reached, so it reads as a tool bug. Response was: %s", response)
                .isNotEqualTo("invalid_parameters");
    }

    @ParameterizedTest(name = "live — both widens together on {0}")
    @ValueSource(strings = {"impact", "search_artifacts"})
    void liveCallSettingBothKeysIsNotRejected(String tool) throws Exception {
        String args = "impact".equals(tool)
                ? "{\"artifactId\":\"java.method:x\",\"includeMentions\":true,\"includeMay\":true}"
                : "{\"query\":\"order\",\"includeMentions\":true,\"includeMay\":true}";

        assertThat(call(tool, args).path("error").textValue()).isNotEqualTo("invalid_parameters");
    }

    @ParameterizedTest(name = "the allow-list widening did not loosen {0}")
    @ValueSource(strings = {"impact", "search_artifacts"})
    void unknownKeysAreStillRejected(String tool) throws Exception {
        // The control on the two cells above: adding entries to an allow-list must not turn the seam
        // lenient. Without this, "not invalid_parameters" would also be satisfied by a broken check.
        String args = "impact".equals(tool)
                ? "{\"artifactId\":\"java.method:x\",\"__totally_unknown_key__\":true}"
                : "{\"query\":\"order\",\"__totally_unknown_key__\":true}";

        assertThat(call(tool, args).path("error").textValue()).isEqualTo("invalid_parameters");
    }

    // ---- leg 3: the tool handles parse the keys ---------------------------------------------------

    @DisplayName("leg 3 — ImpactTool.handle threads both widens into RetrievalControls")
    @ParameterizedTest(name = "includeMentions={0} includeMay={1}")
    @CsvSource({"false,false", "true,false", "false,true", "true,true"})
    void impactToolParsesBothWidens(boolean mentions, boolean may) {
        CapturingRetrievalService service = new CapturingRetrievalService();
        new ImpactTool(new McpRetrievalFacade(service)).handle(java.util.Map.of(
                "artifactId", "java.method:x", "includeMentions", mentions, "includeMay", may));

        assertThat(service.lastQuery.controls().includeMentions()).isEqualTo(mentions);
        assertThat(service.lastQuery.controls().includeMay()).isEqualTo(may);
    }

    @DisplayName("leg 3 — omitting the keys yields false, matching the schema default")
    @org.junit.jupiter.api.Test
    void impactToolDefaultsBothWidensToFalse() {
        CapturingRetrievalService service = new CapturingRetrievalService();
        new ImpactTool(new McpRetrievalFacade(service))
                .handle(java.util.Map.of("artifactId", "java.method:x"));

        assertThat(service.lastQuery.controls().includeMentions()).isFalse();
        assertThat(service.lastQuery.controls().includeMay()).isFalse();
    }

    @DisplayName("leg 3 — SearchArtifactsTool.handle threads both widens into RetrievalControls")
    @ParameterizedTest(name = "includeMentions={0} includeMay={1}")
    @CsvSource({"false,false", "true,false", "false,true", "true,true"})
    void searchArtifactsToolParsesBothWidens(boolean mentions, boolean may) {
        // The final review's Critical: leg 3 had cells for ImpactTool ONLY, so DELETING the two
        // `.withIncludeMentions(...)/.withIncludeMay(...)` lines in SearchArtifactsTool left the whole suite
        // green. The schema cells (leg 1), the allow-list cells (leg 2) and the live cells all pass on a tool
        // that accepts the keys and throws them away — accepted-and-ignored is precisely what leg 3 exists to
        // catch, and it must be asserted per TOOL, not per feature.
        CapturingSearchService service = new CapturingSearchService();
        new SearchArtifactsTool(new McpRetrievalFacade(service)).handle(java.util.Map.of(
                "query", "order", "includeMentions", mentions, "includeMay", may));

        assertThat(service.lastControls).as("the tool must reach the service at all").isNotNull();
        assertThat(service.lastControls.includeMentions()).isEqualTo(mentions);
        assertThat(service.lastControls.includeMay()).isEqualTo(may);
    }

    @DisplayName("leg 3 — search_artifacts omitting the keys yields false, matching the schema default")
    @org.junit.jupiter.api.Test
    void searchArtifactsToolDefaultsBothWidensToFalse() {
        CapturingSearchService service = new CapturingSearchService();
        new SearchArtifactsTool(new McpRetrievalFacade(service)).handle(java.util.Map.of("query", "order"));

        assertThat(service.lastControls).isNotNull();
        assertThat(service.lastControls.includeMentions()).isFalse();
        assertThat(service.lastControls.includeMay()).isFalse();
    }

    /**
     * Captures the RetrievalControls {@code search_artifacts} builds. The 4-/5-/6-arg overloads all funnel
     * into this 8-arg one in {@code RetrievalService}, so overriding it alone catches every dispatch shape
     * the facade can take. Delegates to {@code super} so the tool still gets a real (not-indexed) response
     * and the facade's binding-verdict rewrite runs exactly as in production.
     */
    private static final class CapturingSearchService
            extends io.effective.retrieval.core.runtime.service.RetrievalService {
        private io.effective.retrieval.core.api.model.RetrievalControls lastControls;

        @Override
        public io.effective.retrieval.core.api.model.AgentNavigationResponse<
                io.effective.retrieval.core.api.model.RankedResult> searchArtifactsForAgent(
                String query, String kindFilter, String moduleFilter,
                io.effective.retrieval.core.api.model.RetrievalControls controls, String cursor,
                boolean invalidTestScope, boolean invalidMinConfidence, boolean invalidPhase) {
            lastControls = controls;
            return super.searchArtifactsForAgent(query, kindFilter, moduleFilter, controls, cursor,
                    invalidTestScope, invalidMinConfidence, invalidPhase);
        }
    }

    /** Captures the ImpactQuery the tool builds, so leg 3 is asserted on the CONTROLS, not on a payload. */
    private static final class CapturingRetrievalService
            extends io.effective.retrieval.core.runtime.service.RetrievalService {
        private io.effective.retrieval.core.api.model.ImpactQuery lastQuery;

        @Override
        public io.effective.retrieval.core.api.model.ImpactResult impact(
                io.effective.retrieval.core.api.model.ImpactQuery query) {
            lastQuery = query;
            return new io.effective.retrieval.core.api.model.ImpactResult("java.method:x", List.of(),
                    io.effective.retrieval.core.api.model.GenerationFreshnessState.CURRENT, null, List.of());
        }
    }

    // ---- helpers ---------------------------------------------------------------------------------

    private static JsonNode schema(String file) throws Exception {
        try (InputStream in = CallsFacetWidenControlsParityTest.class.getClassLoader()
                .getResourceAsStream("mcp/tools/" + file)) {
            assertThat(in).as("schema resource mcp/tools/%s", file).isNotNull();
            return MAPPER.readTree(in);
        }
    }

    private static JsonNode call(String tool, String argumentsJson) throws Exception {
        JsonNode response = McpEntrypointFixture.responses(McpEntrypointFixture.invoke(
                McpServerMain.gatewayForTier(true),
                McpEntrypointFixture.frame(
                        "{\"jsonrpc\":\"2.0\",\"id\":\"t\",\"method\":\"tools/call\",\"params\":{\"name\":\""
                                + tool + "\",\"arguments\":" + argumentsJson + "}}")).stdout()).get(0);
        return McpEntrypointFixture.toolCallContent(response);
    }
}
