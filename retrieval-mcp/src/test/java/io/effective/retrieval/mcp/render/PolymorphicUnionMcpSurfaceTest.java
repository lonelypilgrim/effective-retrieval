package io.effective.retrieval.mcp.render;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * CG2 (Feature 274, Phase 6 / Principle V): the polymorphic union surfaces on MCP — the traverse JSON
 * payload exposes the per-caller {@code callerConfidences}/{@code callerVia} maps (T035), the impact
 * renderer surfaces the {@code via=overrides} linkType + INFERRED for polymorphic members (T036), and the
 * published traverse + impact JSON schemas declare the new contract surface (T035/T037a).
 */
class PolymorphicUnionMcpSurfaceTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    // ---- T035: traverse payload exposes callerConfidences + callerVia ------------------------------

    @Test
    void traversePayloadExposesPerCallerMaps() {
        RetrievalService.TraverseResult result = new RetrievalService.TraverseResult(
                "FRESH",
                List.of(new RetrievalService.TraversePath(
                        List.of("java.method:p.Svc#m()", "java.method:p.ImplA#m()", "java.method:p.Ca#run()"),
                        List.of("overrides", "calls"), 2, 1.0)),
                false, List.of(), null,
                Map.of("java.method:p.Ca#run()", Confidence.INFERRED,
                        "java.method:p.Ci#run()", Confidence.HEURISTIC),
                Map.of("java.method:p.Ca#run()", "overrides", "java.method:p.Ci#run()", "calls"));

        Map<String, Object> payload = TraverseRenderer.toPayload(result);

        @SuppressWarnings("unchecked")
        Map<String, Object> confidences = (Map<String, Object>) payload.get("callerConfidences");
        @SuppressWarnings("unchecked")
        Map<String, Object> via = (Map<String, Object>) payload.get("callerVia");
        assertThat(confidences)
                .containsEntry("java.method:p.Ca#run()", "INFERRED")
                .containsEntry("java.method:p.Ci#run()", "HEURISTIC");
        assertThat(via)
                .containsEntry("java.method:p.Ca#run()", "overrides")
                .containsEntry("java.method:p.Ci#run()", "calls");
    }

    @Test
    void traverseMarkdownSurfaceShowsOverridesWaypointForCliParity() {
        // CG2 (Cursor-diff fold): MCP JSON (toPayload) and the human/CLI markdown render share the SAME
        // TraverseRenderer over the SAME RetrievalService.TraverseResult, so the polymorphic provenance is
        // surfaced on BOTH surfaces. The markdown path emits the [overrides] waypoint hop in the caller
        // path (the CLI-visible reach mechanism), parity with the JSON callerVia map.
        RetrievalService.TraverseResult result = new RetrievalService.TraverseResult(
                "FRESH",
                List.of(new RetrievalService.TraversePath(
                        List.of("java.method:p.Svc#m()", "java.method:p.ImplA#m()", "java.method:p.Ca#run()"),
                        List.of("overrides", "calls"), 2, 1.0)),
                false, List.of(), null,
                Map.of("java.method:p.Ca#run()", Confidence.INFERRED),
                Map.of("java.method:p.Ca#run()", "overrides"));

        String markdown = new TraverseRenderer(ResponseFormat.MARKDOWN).render(result);

        assertThat(markdown).contains("[overrides] java.method:p.ImplA#m()");
        assertThat(markdown).contains("[calls] java.method:p.Ca#run()");
    }

    @Test
    void traversePayloadOmitsMapsWhenEmptyForByteIdentity() {
        RetrievalService.TraverseResult result = new RetrievalService.TraverseResult(
                "FRESH", List.of(), false, List.of());

        Map<String, Object> payload = TraverseRenderer.toPayload(result);

        assertThat(payload).doesNotContainKey("callerConfidences");
        assertThat(payload).doesNotContainKey("callerVia");
    }

    // ---- T036: impact renderer surfaces via=overrides + INFERRED for polymorphic members ------------

    @Test
    void impactMarkdownRendersOverridesViaAndInferredConfidence() {
        ImpactResult result = new ImpactResult("java.method:p.Svc#m()",
                List.of(new ImpactHop("java.method:p.Ca#run()", "java.method", "Ca.run", 2, "overrides",
                        "src/Ca.java:L1", Confidence.INFERRED)),
                GenerationFreshnessState.CURRENT, null, List.of());

        String rendered = new ImpactRenderer(ResponseFormat.MARKDOWN).render(result);

        assertThat(rendered).contains("- via: [overrides]");
        assertThat(rendered).contains("confidence: INFERRED");
    }

    // ---- T035 / T037a: published JSON schemas declare the new contract surface ----------------------

    @Test
    void traverseSchemaDeclaresCallerMaps() throws Exception {
        JsonNode schema = loadSchema("traverse.schema.json");
        JsonNode props = schema.path("outputSchema").path("oneOf").get(0).path("properties");
        assertThat(props.has("callerConfidences")).isTrue();
        assertThat(props.has("callerVia")).isTrue();
    }

    @Test
    void impactSchemaDocumentsBudgetDiagnostic() throws Exception {
        JsonNode schema = loadSchema("impact.schema.json");
        // The diagnostics field description names the CG2 budget code so an agent sees the bound.
        String diagnosticsDoc = findDiagnosticsDescription(schema);
        assertThat(diagnosticsDoc).contains("impact.search_budget_exhausted");
    }

    private String findDiagnosticsDescription(JsonNode schema) {
        JsonNode oneOf = schema.path("outputSchema").path("oneOf");
        for (JsonNode variant : oneOf) {
            JsonNode diag = variant.path("properties").path("diagnostics");
            if (diag.has("description")) {
                return diag.path("description").asText();
            }
        }
        return "";
    }

    private JsonNode loadSchema(String name) throws Exception {
        Path schemaPath = Path.of("src/main/resources/mcp/tools", name);
        return MAPPER.readTree(Files.readString(schemaPath));
    }
}
