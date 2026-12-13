package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 372, FR-016a / SC-006a — {@code get_plugin_info}'s response envelope must be DECLARED, not
 * merely emitted.
 *
 * <p>The schema was {@code {"type": "object"}}, which admits anything. So the {@code diagnostics}
 * field this feature adds would have <b>passed</b> while being invisible to a validating client —
 * this feature's own defect class, turned on the fix. The spec gate caught it; the schema now
 * declares the three modes the tool actually has (feature 176 merged {@code list_plugins},
 * {@code list_plugin_tools} and {@code get_plugin_docs} into one tool).
 *
 * <p>Convention followed rather than invented: {@code get_cluster_info}'s {@code outputSchema}
 * already declares {@code required} + {@code properties} and already carries a {@code diagnostics}
 * array.
 */
class PluginInfoOutputSchemaTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final PluginMetadataTools tools = new PluginMetadataTools();

    private static JsonNode schema() throws IOException {
        try (InputStream in = PluginInfoOutputSchemaTest.class.getClassLoader()
                .getResourceAsStream("mcp/tools/get_plugin_info.schema.json")) {
            assertThat(in).as("the tool schema must be on the classpath").isNotNull();
            return JSON.readTree(in).path("outputSchema");
        }
    }

    private static List<String> required(JsonNode node) {
        List<String> out = new ArrayList<>();
        node.path("required").forEach(n -> out.add(n.asText()));
        return out;
    }

    @Test
    @DisplayName("the outputSchema is no longer the anything-goes object")
    void theOutputSchemaIsDeclared() throws IOException {
        JsonNode out = schema();

        assertThat(out.has("properties"))
                .as("an outputSchema of {\"type\":\"object\"} admits any field, so a diagnostic the "
                        + "client cannot see would validate — which is not reporting it at all")
                .isTrue();
        assertThat(out.path("properties").has("plugins")).isTrue();
        assertThat(out.path("properties").has("tools")).isTrue();
        assertThat(out.path("properties").has("diagnostics")).isTrue();
    }

    @Test
    @DisplayName("every per-plugin field the tool serves is declared REQUIRED, diagnostics included")
    void perPluginFieldsAreDeclaredRequired() throws IOException {
        JsonNode item = schema().path("properties").path("plugins").path("items");

        assertThat(required(item))
                .as("per-plugin diagnostics IS required: ResponseJson Rule 1 strips empty MAP "
                        + "entries but not record fields, so this one is always emitted. The "
                        + "response-level diagnostics is the opposite case and is declared-only")
                .containsExactlyInAnyOrder("pluginId", "version", "state", "toolNames",
                        "documentationSections", "diagnostics");
    }

    @Test
    @DisplayName("the served payload carries exactly the declared per-plugin fields — schema and code agree")
    void theServedPayloadMatchesTheDeclaredFields() throws IOException {
        List<String> declared = new ArrayList<>();
        schema().path("properties").path("plugins").path("items").path("properties")
                .fieldNames().forEachRemaining(declared::add);
        JsonNode served = JSON.valueToTree(tools.pluginSummaries());

        assertThat(served).as("the roster must be non-empty or this comparison proves nothing").isNotEmpty();
        for (JsonNode plugin : served) {
            List<String> actual = new ArrayList<>();
            plugin.fieldNames().forEachRemaining(actual::add);
            assertThat(actual)
                    .as("a field served but not declared is invisible to a validating client; a field "
                            + "declared but not served breaks the contract in the other direction")
                    .containsExactlyInAnyOrderElementsOf(declared);
        }
    }

    /**
     * <b>The C2 regression guard — the fix shipped without one.</b> The tools-mode payload is
     * literally {@code {}}: no plugin declares a tool, clean discovery adds no diagnostics, and
     * ResponseJson Rule 1 strips both map entries. That exact shape is what made the original
     * {@code oneOf} unsatisfiable, and nothing in the suite pinned it — {@code isEmpty()} passes
     * identically for {@code []} and for a {@code MissingNode}, which is precisely why neither
     * original test could see the defect.
     */
    @Test
    @DisplayName("C2 GUARD: the tools-mode wire payload is exactly {} — the shape that broke oneOf")
    void toolsModeWirePayloadIsTheEmptyObject() {
        PluginMetadataTools.ToolsResponse response = tools.toolsResponse("java-source");

        assertThat(io.effective.retrieval.core.runtime.output.ResponseJson.toJson(
                java.util.Map.of("tools", response.tools(), "diagnostics", response.diagnostics())))
                .as("if this ever stops being {}, the schema's shape assumptions must be re-checked — "
                        + "and if a mode-discriminating oneOf is ever re-added, this is the payload it "
                        + "has to accept")
                .isEqualTo("{}");
    }

    /**
     * <b>SC-006a, finally exercised on the WIRE.</b> Every earlier diagnostics assertion in this
     * feature stopped at the Java object; the diff gate pointed out that the populated response-level
     * shape had never been through {@code ResponseJson}. That matters precisely because Rule 1's
     * map-entry stripping is what makes the empty case vanish — so the populated case is the only one
     * that proves the key can appear at all.
     */
    @Test
    @DisplayName("SC-006a (wire): a populated response-level diagnostics list survives ResponseJson")
    void populatedResponseLevelDiagnosticsReachTheWire() throws IOException {
        String cleanWire = io.effective.retrieval.core.runtime.output.ResponseJson.toJson(
                java.util.Map.of("plugins", tools.pluginSummaries(), "diagnostics", List.<String>of()));
        String failedWire = io.effective.retrieval.core.runtime.output.ResponseJson.toJson(
                java.util.Map.of("plugins", tools.pluginSummaries(),
                        "diagnostics", List.of("plugin.discovery_failed:com.example.Broken")));

        assertThat(JSON.readTree(cleanWire).has("diagnostics"))
                .as("clean: the empty map entry is stripped by Rule 1 — absent means no diagnostics")
                .isFalse();
        assertThat(JSON.readTree(failedWire).path("diagnostics"))
                .as("populated: the key reaches the wire, so a failure is genuinely reportable and the "
                        + "absent case above means 'nothing wrong' rather than 'never checked'")
                .isNotEmpty();
        assertThat(JSON.readTree(failedWire).path("diagnostics").get(0).asText())
                .isEqualTo("plugin.discovery_failed:com.example.Broken");
    }

    /**
     * FR-008 through the LIVE path's first half. The envelope test drives {@code summariesFrom}
     * directly; this pins that {@code PluginLifecycleService.evaluate} — which production calls before
     * the projection — does not itself collapse duplicate ids.
     */
    @Test
    @DisplayName("FR-008: PluginLifecycleService.evaluate preserves duplicate ids, it does not collapse them")
    void lifecycleServicePreservesDuplicateIds() {
        io.effective.retrieval.core.api.model.PluginDescriptor first = tools.discover().descriptors().get(0);

        List<io.effective.retrieval.core.api.model.PluginLifecycleRecord> records =
                new io.effective.retrieval.core.runtime.plugin.PluginLifecycleService()
                        .evaluate(List.of(first, first));

        assertThat(records)
                .as("evaluate maps 1:1 over descriptors; if it deduplicated, FR-008's duplicate-id "
                        + "envelope could never fire in production no matter what the projection did")
                .hasSize(2);
    }

    @Test
    @DisplayName("SC-006a: the diagnostics array is present in BOTH shapes — empty and populated")
    void diagnosticsAppearInBothShapes() {
        JsonNode clean = JSON.valueToTree(tools.pluginSummaries());
        assertThat(clean).allSatisfy(plugin -> assertThat(plugin.has("diagnostics"))
                .as("a clean plugin carries the field as an EMPTY array — record fields survive "
                        + "ResponseJson Rule 1, unlike map entries")
                .isTrue());

        // The populated shape, via the synthetic seam — the live classpath has no unmet dependency,
        // so without this the populated arm would never be exercised and the schema would only ever
        // have been validated against empties.
        JsonNode populated = JSON.valueToTree(tools.summariesFrom(List.of(
                new io.effective.retrieval.core.api.model.PluginLifecycleRecord(
                        "needy", "1.0", "[0.1,1.0)", List.of("java.class"), List.of("calls"),
                        List.of(), List.of(), "isolated-plugin-classloader-parent-first-core",
                        io.effective.retrieval.core.api.model.PluginLifecycleState.FAILED,
                        List.of("plugin.required_missing:absent-plugin")))));

        assertThat(populated.get(0).path("diagnostics"))
                .as("the populated shape must reach the wire, not stop at the lifecycle record")
                .isNotEmpty();
        assertThat(populated.get(0).path("diagnostics").get(0).asText())
                .isEqualTo("plugin.required_missing:absent-plugin");
    }
}
