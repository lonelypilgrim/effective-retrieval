package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.mcp.McpServerMain;
import io.effective.retrieval.mcp.McpToolGateway;
import io.effective.retrieval.mcp.tools.GetToolDocsTool;
import io.effective.retrieval.mcp.tools.ToolDocsService;
import java.io.InputStream;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * Feature 177 / 199 (US2, FR-006..FR-010, SC-003/SC-007): {@code get_tool_docs} returns lossless full docs for
 * EVERY registered tool regardless of the active tier; section selection works; unknown tool/section yield
 * structured errors (never an empty/null success). Feature 199 closed the 3-tool gap
 * ({@code assemble_related_context}, {@code read_cached_result}, {@code get_tool_docs}).
 */
class GetToolDocsTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    /** The full Advanced-tier registered surface — the authoritative set every tool must document. */
    private static final List<String> ALL_REGISTERED =
            McpServerMain.gatewayForTier(true).descriptors().stream()
                    .map(PluginToolDescriptor::name)
                    .sorted()
                    .collect(Collectors.toUnmodifiableList());

    /** Feature 199: the 3 tools the catalog previously rejected. */
    private static final List<String> NEWLY_DOCUMENTED =
            List.of("assemble_related_context", "read_cached_result", "get_tool_docs");

    private final GetToolDocsTool tool = new GetToolDocsTool();

    @Test
    @SuppressWarnings("unchecked")
    void newlyDocumentedToolsSucceedForEverySection() {
        // Feature 199 (US1, FR-006): the 3 previously-rejected tools now resolve every section with real shape.
        for (String toolName : NEWLY_DOCUMENTED) {
            assertThat(ToolDocsService.isKnownTool(toolName)).as("catalog covers %s", toolName).isTrue();

            // params / output → non-empty objects.
            JsonNode params = JSON.valueToTree(tool.handle(Map.of("toolName", toolName, "section", "params")));
            assertThat(params.isObject()).as("params for %s is an object", toolName).isTrue();
            assertThat(params.size()).as("params for %s is non-empty", toolName).isGreaterThan(0);

            JsonNode output = JSON.valueToTree(tool.handle(Map.of("toolName", toolName, "section", "output")));
            assertThat(output.isObject()).as("output for %s is an object", toolName).isTrue();
            assertThat(output.size()).as("output for %s is non-empty", toolName).isGreaterThan(0);

            // manual → non-blank prose.
            Object manual = tool.handle(Map.of("toolName", toolName, "section", "manual"));
            assertThat(manual).as("manual for %s is a String", toolName).isInstanceOf(String.class);
            assertThat((String) manual).as("manual for %s is non-blank", toolName).isNotBlank();

            // all → aggregate carries every key.
            Map<String, Object> all = (Map<String, Object>) tool.handle(Map.of("toolName", toolName));
            assertThat(all).as("all-section for %s", toolName)
                    .containsKeys("toolName", "manual", "params", "output", "examples");
            assertThat(all.get("toolName")).isEqualTo(toolName);
        }
    }

    @Test
    void newlyDocumentedToolsHaveExactExamplesShape() {
        // FR-003: examples resolve to an EMPTY collection for the two tools without examples (a valid,
        // passing section — not an error), and to the 4-element collection authored for get_tool_docs.
        assertThat(tool.handle(Map.of("toolName", "read_cached_result", "section", "examples")))
                .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.list(Object.class))
                .isEmpty();
        assertThat(tool.handle(Map.of("toolName", "assemble_related_context", "section", "examples")))
                .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.list(Object.class))
                .isEmpty();
        Object examples = tool.handle(Map.of("toolName", "get_tool_docs", "section", "examples"));
        assertThat(examples).isInstanceOf(Collection.class);
        assertThat((Collection<?>) examples).as("get_tool_docs carries its 4 schema examples").hasSize(4);
    }

    @Test
    @SuppressWarnings("unchecked")
    void unknownSectionStillRejectedForANewlyDocumentedTool() {
        // FR-006: section validation is preserved for the newly-added tools too.
        Map<String, Object> error = (Map<String, Object>)
                tool.handle(Map.of("toolName", "get_tool_docs", "section", "bogus"));
        assertThat(error.get("error")).isEqualTo("invalid_parameters");
        assertThat(String.valueOf(error.get("message")))
                .contains("bogus")
                .contains("params|output|manual|examples|all");
    }

    @Test
    @SuppressWarnings("unchecked")
    void allSectionForACoreToolReturnsManualParamsOutputExamples() {
        Map<String, Object> docs = (Map<String, Object>) tool.handle(Map.of("toolName", "traverse"));

        assertThat(docs).containsKeys("toolName", "manual", "params", "output", "examples");
        assertThat(docs.get("toolName")).isEqualTo("traverse");
        assertThat(String.valueOf(docs.get("manual"))).contains("dependency graph");
        // The rich per-property descriptions are recoverable here (present in params), even though the served
        // tools/list inputSchema strips them (the lossless-relocation parity, FR-010).
        assertThat(JSON.valueToTree(docs.get("params")).path("properties").size()).isGreaterThan(0);
        assertThat(JSON.valueToTree(docs.get("output")).isObject()).isTrue();
        assertThat(docs.get("examples")).isInstanceOf(List.class);
    }

    @Test
    void eachSectionReturnsOnlyThatSection() {
        assertThat(tool.handle(Map.of("toolName", "impact", "section", "manual"))).isInstanceOf(String.class);
        assertThat(JSON.valueToTree(tool.handle(Map.of("toolName", "impact", "section", "params"))).isObject())
                .isTrue();
        assertThat(JSON.valueToTree(tool.handle(Map.of("toolName", "impact", "section", "output"))).isObject())
                .isTrue();
        assertThat(tool.handle(Map.of("toolName", "impact", "section", "examples"))).isInstanceOf(List.class);
    }

    @Test
    void getToolDocsWorksForAnAdvancedToolWhileTheGatewayIsCoreOnly() {
        // FR-008: tier-independent catalog — Core-only mode still documents an Advanced tool.
        McpToolGateway core = McpServerMain.gatewayForTier(false);
        assertThat(core.descriptors().stream().map(d -> d.name()))
                .doesNotContain("validate_refactoring"); // genuinely unregistered in Core-only.

        Object docs = tool.handle(Map.of("toolName", "validate_refactoring"));

        assertThat(docs).isInstanceOf(Map.class);
        assertThat(String.valueOf(((Map<?, ?>) docs).get("manual"))).contains("contract");
    }

    @Test
    @SuppressWarnings("unchecked")
    void unknownToolReturnsStructuredErrorListingValidTools() {
        Map<String, Object> error = (Map<String, Object>) tool.handle(Map.of("toolName", "does_not_exist"));

        assertThat(error.get("error")).isEqualTo("invalid_parameters");
        assertThat(error.get("tool")).isEqualTo("get_tool_docs");
        assertThat(String.valueOf(error.get("message")))
                .contains("does_not_exist")
                .contains("search_artifacts")
                .contains("manage_snapshot");
    }

    @Test
    @SuppressWarnings("unchecked")
    void unknownSectionReturnsStructuredErrorListingValidSections() {
        Map<String, Object> error =
                (Map<String, Object>) tool.handle(Map.of("toolName", "search_artifacts", "section", "bogus"));

        assertThat(error.get("error")).isEqualTo("invalid_parameters");
        assertThat(String.valueOf(error.get("message")))
                .contains("bogus")
                .contains("params|output|manual|examples|all");
    }

    @Test
    @SuppressWarnings("unchecked")
    void missingToolNameReturnsStructuredError() {
        Map<String, Object> error = (Map<String, Object>) tool.handle(Map.of());

        assertThat(error.get("error")).isEqualTo("invalid_parameters");
        assertThat(String.valueOf(error.get("message"))).contains("toolName is required");
    }

    @Test
    void losslessParityForAllRegisteredTools() throws Exception {
        // SC-003: get_tool_docs reconstructs the full pre-slim documentation for every REGISTERED tool: the
        // rich on-disk params (WITH descriptions), the outputSchema, and a non-empty lossless manual.
        for (String toolName : ALL_REGISTERED) {
            assertThat(ToolDocsService.isKnownTool(toolName)).as("catalog covers %s", toolName).isTrue();

            JsonNode params = JSON.valueToTree(ToolDocsService.docs(toolName, "params"));
            JsonNode onDiskParams = loadOnDiskSection(toolName, "inputSchema");
            assertThat(params).as("params for %s round-trips the on-disk inputSchema", toolName)
                    .isEqualTo(onDiskParams);

            JsonNode output = JSON.valueToTree(ToolDocsService.docs(toolName, "output"));
            JsonNode onDiskOutput = loadOnDiskSection(toolName, "outputSchema");
            assertThat(onDiskOutput.isObject()).as("on-disk output schema for %s", toolName).isTrue();
            String reference = "For compacted row defaults, call get_tool_docs with toolName=get_tool_docs section=manual "
                    + "or run er tool-docs get_tool_docs --section manual.";
            String originalDescription = onDiskOutput.path("description").asText("");
            ((ObjectNode) onDiskOutput).put("description", originalDescription.isEmpty()
                    ? reference : originalDescription + " " + reference);
            assertThat(output).as("output for %s preserves the source schema plus the row defaults reference", toolName)
                    .isEqualTo(onDiskOutput);

            String manual = ToolDocsService.manual(toolName);
            assertThat(manual).as("manual for %s is non-blank lossless prose", toolName).isNotBlank();
        }
    }

    @Test
    void overlongToolsManualIsTheLosslessRichProseNotTheSlimSentence() {
        // FIX 1: for every one of the 7 over-long tools the slim served one-sentence DESCRIPTION was shortened,
        // but the rich pre-slim paragraph is preserved verbatim in MANUAL and recoverable via get_tool_docs.
        // For each tool we assert (a) the lossless MANUAL still strictly CONTAINS a stable discriminating
        // key-phrase from its original rich prose (a phrase absent from the slim sentence), and (b) the MANUAL
        // is strictly LONGER than the served one-sentence DESCRIPTION. This guards against a future accidental
        // shortening of a MANUAL silently slipping this lossless-superset gate.
        //
        // Stable key-phrase per tool — verified present in MANUAL AND absent from the slim DESCRIPTION:
        Map<String, String> keyPhrases = Map.of(
                "recommend_tests", "TIER HONESTY",
                "assemble_fix_context", "resolutionStrategy",
                "get_architecture", "uncertainty summary",
                "get_code_fragment", "262144 bytes",
                "search_source", "subordinate to search_artifacts",
                "get_test_coverage", "064 redirect",
                "validate_refactoring", "PRE-FLIGHT contract-safety");

        // The Advanced gateway registers all 20 tools, so every over-long tool's served one-sentence
        // DESCRIPTION is observable by name here (Core-only would omit the 4 Advanced ones).
        Map<String, String> servedDescriptions = new java.util.HashMap<>();
        McpServerMain.gatewayForTier(true).descriptors()
                .forEach(d -> servedDescriptions.put(d.name(), d.description()));

        for (Map.Entry<String, String> entry : keyPhrases.entrySet()) {
            String toolName = entry.getKey();
            String phrase = entry.getValue();
            String manual = ToolDocsService.manual(toolName);
            String served = servedDescriptions.get(toolName);

            assertThat(served).as("served one-sentence description for %s is registered", toolName).isNotNull();
            assertThat(manual)
                    .as("MANUAL for %s preserves its rich-prose key-phrase '%s'", toolName, phrase)
                    .contains(phrase);
            assertThat(served)
                    .as("the slim served description for %s does NOT carry the rich key-phrase '%s'",
                            toolName, phrase)
                    .doesNotContain(phrase);
            assertThat(manual.length())
                    .as("MANUAL for %s is the lossless rich prose, strictly longer than the slim "
                            + "one-sentence description", toolName)
                    .isGreaterThan(served.length());
        }
    }

    private static JsonNode loadOnDiskSection(String toolName, String section) throws Exception {
        String ref = "mcp/tools/" + toolName + ".schema.json";
        try (InputStream input = GetToolDocsTest.class.getClassLoader().getResourceAsStream(ref)) {
            assertThat(input).as("on-disk schema for %s", toolName).isNotNull();
            return JSON.readTree(input).path(section);
        }
    }
}
