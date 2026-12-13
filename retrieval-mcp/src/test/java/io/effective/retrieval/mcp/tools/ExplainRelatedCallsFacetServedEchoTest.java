package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.context.EvidenceRecord;
import io.effective.retrieval.core.runtime.explain.ProofHop;
import io.effective.retrieval.core.runtime.explain.ProofPath;
import io.effective.retrieval.core.runtime.explain.ProofTrace;
import io.effective.retrieval.mcp.render.ExplainRelatedRenderer;
import io.effective.retrieval.mcp.render.ResponseFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 343, FR-008 — the SERVED-output half of the {@code explain_related} echo.
 *
 * <p>{@code ExplainRelatedCallsFacetEchoTest} (in {@code retrieval-core-runtime}) proves the formatter puts
 * the keys on the {@code ProofHop}. That is necessary and not sufficient: a hop carrying a field that no
 * renderer emits is invisible to every client. PG-3 requires the pin to be a served-output assertion, so
 * this class reads the two things a client actually receives — the MCP JSON payload map and the rendered
 * markdown — and asserts BOTH carry the keys.
 *
 * <p>Emitting only when present is deliberate: a non-{@code calls} hop and a pre-343 unlabelled hop stay
 * byte-identical to the previous payload, so this echo adds no noise to the surfaces it says nothing about.
 */
class ExplainRelatedCallsFacetServedEchoTest {

    @Test
    @DisplayName("the MCP hop map carries invocationForm and targetResolution for a labelled calls hop")
    @SuppressWarnings("unchecked")
    void mcpPayloadCarriesBothKeys() {
        Map<String, Object> payload = ExplainRelatedTool.toPayload(trace("proof"));

        List<Map<String, Object>> paths = (List<Map<String, Object>>) payload.get("paths");
        List<Map<String, Object>> hops = (List<Map<String, Object>>) paths.get(0).get("hops");

        assertThat(hops.get(0)).containsEntry("invocationForm", "method-ref")
                .containsEntry("targetResolution", "must");
    }

    @Test
    @DisplayName("the MCP hop map OMITS the keys for a non-calls hop rather than emitting nulls")
    @SuppressWarnings("unchecked")
    void mcpPayloadOmitsTheKeysWhereTheyDoNotApply() {
        Map<String, Object> payload = ExplainRelatedTool.toPayload(trace("proof"));

        List<Map<String, Object>> paths = (List<Map<String, Object>>) payload.get("paths");
        List<Map<String, Object>> hops = (List<Map<String, Object>>) paths.get(0).get("hops");

        assertThat(hops.get(1)).doesNotContainKeys("invocationForm", "targetResolution");
    }

    @Test
    @DisplayName("the rendered output carries the keys too — the CLI reads this renderer")
    void renderedOutputCarriesBothKeys() {
        // A carrier that reached only the MCP JSON would leave `er explain` blind to the same fact, which
        // is the MCP/CLI parity gap this cell exists to close.
        String markdown = new ExplainRelatedRenderer(ResponseFormat.MARKDOWN).render(trace("proof"));

        assertThat(markdown).contains("invocationForm=method-ref");
        assertThat(markdown).contains("targetResolution=must");
    }

    @Test
    @DisplayName("the rendered non-calls hop line is unchanged")
    void renderedNonCallsHopIsUnchanged() {
        String markdown = new ExplainRelatedRenderer(ResponseFormat.MARKDOWN).render(trace("proof"));

        // The `writes` hop line must not acquire an empty `{}` decoration.
        assertThat(markdown).doesNotContain("{}");
    }

    @Test
    @DisplayName("summary style still echoes the keys — the echo is not an evidence-only detail")
    void summaryStyleStillEchoesTheKeys() {
        // `style=summary` omits evidenceRefs. The facet keys are a property of the EDGE, not of the
        // evidence packet, so they must survive that trim.
        String markdown = new ExplainRelatedRenderer(ResponseFormat.MARKDOWN).render(trace("summary"));

        assertThat(markdown).contains("invocationForm=method-ref");
    }

    private static ProofTrace trace(String style) {
        Map<String, Integer> mix = new LinkedHashMap<>();
        mix.put("EXACT", 1);
        mix.put("INFERRED", 1);
        // Hop 1 is a `calls` edge labelled method-ref/must — a hop BOTH flagship defaults would drop, and
        // which explain_related must still serve, now with its labels visible.
        ProofHop callsHop = new ProofHop("action:A", "calls", "java.method:S#m()", "EXACT", "invokes",
                "EXACT", false, List.of("ev-1"), "method-ref", "must");
        ProofHop writesHop = new ProofHop("java.method:S#m()", "writes", "db.table:T", "INFERRED", null,
                null, true, List.of("ev-2"));
        ProofPath path = new ProofPath(List.of(callsHop, writesHop), 2, "INFERRED", mix, 0.8);
        EvidenceRecord e1 = new EvidenceRecord("ev-1", "action:A", "src/A.java", 12, 12, "calls", "EXACT",
                "java-source", null, null);
        EvidenceRecord e2 = new EvidenceRecord("ev-2", "java.method:S#m()", "src/S.java", 40, 42, "writes",
                "INFERRED", "mybatis", null, null);
        return new ProofTrace("action:A", "db.table:T", "gen-1", "FRESH", style,
                List.of(path), null, List.of(e1, e2), false, List.of());
    }
}
