package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.tools.GroupedPageReconstruction;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 407 (TQ-006, T026, FR-007, FR-012) — a REAL grouped page (the indexed {@link GroupByGoldenFixture},
 * not a hand-built map) on the two paths that re-shape a page after the tool has built it: the gateway's
 * bound, and the deferred read.
 *
 * <p>The deferred half closes a gap older than this feature: {@code read_cached_result(include=[data])}
 * sliced the cached page to the requested top-level keys only, so {@code dataDefaults} — the merge base
 * the hoister wrote beside {@code data} — was dropped and every hoisted field silently vanished from the
 * rows. A grouped page's {@code files} needs {@code filesDefaults} AND {@code artifactDefaults}.
 */
class GroupedPageBoundedRealFixtureTest {

    @SuppressWarnings("unchecked")
    private static Map<String, Object> page(boolean grouped) throws Exception {
        Map<String, Object> request = new LinkedHashMap<>(Map.of("query", GroupByGoldenFixture.QUERY));
        if (grouped) {
            request.put("groupBy", "file");
        }
        return (Map<String, Object>) GroupByGoldenFixture.shared().invoke("search_artifacts", request);
    }

    private static String text(JsonNode node) {
        return node.toString();
    }

    @Test
    void aBoundedGroupedPageReconstructsToTheFlatPagesFirstKRows() throws Exception {
        Map<String, Object> grouped = page(true);
        List<Map<String, Object>> flatRows = GroupedPageReconstruction.flatRowsFromWire(ResponseJson.toJson(page(false)));
        int whole = ResponseJson.toJson(grouped).getBytes(java.nio.charset.StandardCharsets.UTF_8).length;

        MaddSeamTestSupport s = new MaddSeamTestSupport();
        // A non-MADD probe name, so the gateway bound applies directly (the BoundedPageServedBytesTest pattern).
        s.register("probe_grouped", whole / 2, in -> grouped);
        JsonNode served = s.call("probe_grouped", Map.of());

        assertThat(served.path("truncation").path("reason").asText()).isEqualTo("response_too_large");
        List<Map<String, Object>> rows = GroupedPageReconstruction.flatRowsFromWire(text(served));
        assertThat(rows.size()).as("a strict, non-empty prefix").isBetween(1, flatRows.size() - 1);
        assertThat(rows).isEqualTo(flatRows.subList(0, rows.size()));
        assertThat(served.path("pageInfo").path("returned").asInt()).isEqualTo(rows.size());
        RowDefaultsDocumentationTest.assertWireDefaults("search_artifacts", served, "artifactDefaults");
    }

    @Test
    void aDeferredGroupedPageIsReadBackGroupedAndItsFilesSliceCarriesBothDefaults() throws Exception {
        Map<String, Object> grouped = new LinkedHashMap<>(page(true));
        grouped.put("padding", "x".repeat(40_000)); // over the 32,768-byte MADD threshold
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        s.register("search_artifacts", 262_144, in -> grouped);

        JsonNode envelope = s.call("search_artifacts", Map.of("deliveryPolicy", "auto"));
        assertThat(envelope.path("status").asText()).isEqualTo("deferred");
        String handle = envelope.path("resultHandle").asText();

        JsonNode full = s.call("read_cached_result", Map.of("resultHandle", handle));
        assertThat(full).as("the full read serves the grouped bytes the tool built")
                .isEqualTo(McpEntrypointFixture.JSON.readTree(ResponseJson.toJson(grouped)));

        JsonNode slice = s.call("read_cached_result", Map.of("resultHandle", handle, "include", List.of("files")));
        assertThat(fieldNames(slice)).containsExactly("files", "filesDefaults", "artifactDefaults");
        RowDefaultsDocumentationTest.assertWireDefaults("read_cached_result", slice, "filesDefaults", "artifactDefaults");
        assertThat(GroupedPageReconstruction.flatRowsFromWire(text(slice)))
                .isEqualTo(GroupedPageReconstruction.flatRowsFromWire(ResponseJson.toJson(grouped)));
    }

    @Test
    void aDeferredFlatPagesDataSliceCarriesDataDefaults() throws Exception {
        Map<String, Object> flat = new LinkedHashMap<>(page(false));
        flat.put("padding", "x".repeat(40_000));
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        s.register("search_artifacts", 262_144, in -> flat);
        String handle = s.call("search_artifacts", Map.of("deliveryPolicy", "auto")).path("resultHandle").asText();

        JsonNode slice = s.call("read_cached_result", Map.of("resultHandle", handle, "include", List.of("data")));

        assertThat(fieldNames(slice)).containsExactly("data", "dataDefaults");
        RowDefaultsDocumentationTest.assertWireDefaults("read_cached_result", slice, "dataDefaults");
        assertThat(GroupedPageReconstruction.flatRowsFromWire(text(slice)))
                .as("the sliced rows are the unsliced rows, hoisted fields included")
                .isEqualTo(GroupedPageReconstruction.flatRowsFromWire(ResponseJson.toJson(flat)));
    }

    @Test
    void aNonSearchToolsSlicedSectionCarriesItsDefaults() throws Exception {
        List<Map<String, Object>> impacted = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            impacted.add(new LinkedHashMap<>(Map.of("artifactId", "java.class:a.B" + i, "confidence", "EXACT")));
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("impacted", impacted);
        payload.put("padding", "x".repeat(40_000));
        MaddSeamTestSupport s = new MaddSeamTestSupport();
        s.register("impact", 262_144, in -> payload);
        String handle = s.call("impact", Map.of("deliveryPolicy", "auto")).path("resultHandle").asText();

        JsonNode slice = s.call("read_cached_result", Map.of("resultHandle", handle, "include", List.of("impacted")));

        assertThat(fieldNames(slice)).containsExactly("impacted", "impactedDefaults");
        RowDefaultsDocumentationTest.assertWireDefaults("read_cached_result", slice, "impactedDefaults");
        assertThat(slice.path("impactedDefaults").path("confidence").asText()).isEqualTo("EXACT");
    }

    private static List<String> fieldNames(JsonNode node) {
        List<String> names = new ArrayList<>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }
}
