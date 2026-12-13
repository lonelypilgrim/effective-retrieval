package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.runtime.context.EvidenceRecord;
import io.effective.retrieval.core.runtime.explain.ProofHop;
import io.effective.retrieval.core.runtime.explain.ProofPath;
import io.effective.retrieval.core.runtime.explain.ProofTrace;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.render.TraverseRenderer;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 490 (FR-015, research R6): {@code traverse} and {@code explain_related} serve a hop's {@code linkSites}
 * only where its link carries them, so every row without sites stays byte-identical to the pre-490 payload.
 * ({@code impact}'s rows are pinned by {@code ImportOnlyWidenControlParityTest}.)
 */
class LinkSitesServedPayloadTest {

    @Test
    @SuppressWarnings("unchecked")
    void aTraversePathCarriesLinkSitesOnlyWhenOneOfItsEdgesHasThem() {
        RetrievalService.TraversePath sited = new RetrievalService.TraversePath(List.of("a", "b", "c"),
                List.of("references_type", "calls"), 2, 1.0, List.of(), List.of(),
                List.of(List.of("field", "import-used"), List.of()));
        RetrievalService.TraversePath plain = new RetrievalService.TraversePath(List.of("a", "d"),
                List.of("calls"), 1, 1.0);
        RetrievalService.TraverseResult result = new RetrievalService.TraverseResult("FRESH",
                List.of(sited, plain), false, List.of(), null, Map.of(), Map.of(), Set.of());

        List<Map<String, Object>> data = (List<Map<String, Object>>) TraverseRenderer.toPayload(result, null)
                .get("data");

        assertThat(data.get(0)).containsEntry("linkSites", List.of(List.of("field", "import-used"), List.of()));
        assertThat(data.get(1)).doesNotContainKey("linkSites");
    }

    /**
     * Feature 492 (US4, T024): the served-schema conformance for a traverse row that carries {@code linkSites}:
     * every key the row serves is named by the schema's {@code data} documentation, {@code linkSites} included.
     */
    @Test
    @SuppressWarnings("unchecked")
    void theTraverseSchemaDocumentsEveryKeyOfARowThatCarriesLinkSites() throws Exception {
        RetrievalService.TraversePath sited = new RetrievalService.TraversePath(List.of("a", "b"),
                List.of("references_type"), 1, 1.0, List.of(), List.of(), List.of(List.of("field")));
        RetrievalService.TraverseResult result = new RetrievalService.TraverseResult("FRESH", List.of(sited), false,
                List.of(), null, Map.of(), Map.of(), Set.of());
        Map<String, Object> row = ((List<Map<String, Object>>) TraverseRenderer.toPayload(result, null)
                .get("data")).getFirst();
        assertThat(row).containsKey("linkSites");

        JsonNode data;
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("mcp/tools/traverse.schema.json")) {
            data = new ObjectMapper().readTree(in).path("outputSchema").path("oneOf").path(0).path("properties")
                    .path("data");
        }
        assertThat(data.path("type").asText()).isEqualTo("array");
        String description = data.path("description").asText();
        assertThat(row.keySet()).allSatisfy(key -> assertThat(description).contains(key));
        assertThat(description).contains("linkSites, parallel to linkTypes");
    }

    @Test
    @SuppressWarnings("unchecked")
    void anExplainRelatedHopCarriesLinkSitesOnlyWhenItsLinkHasThem() {
        ProofHop sited = new ProofHop("java.field:p.U#t", "references_type", "java.class:p.T", "EXACT", null, null,
                false, List.of("ev-1"), null, null, List.of("field"));
        ProofHop plain = new ProofHop("java.class:p.T", "declares", "java.method:p.T#a()", "EXACT", null, null,
                false, List.of("ev-2"));
        ProofPath path = new ProofPath(List.of(sited, plain), 2, "EXACT", Map.of("EXACT", 2), 1.0);
        EvidenceRecord e1 = new EvidenceRecord("ev-1", "java.field:p.U#t", "src/U.java", 3, 3, "references_type",
                "EXACT", "java-source", null, null);
        EvidenceRecord e2 = new EvidenceRecord("ev-2", "java.class:p.T", "src/T.java", 5, 5, "declares", "EXACT",
                "java-source", null, null);
        ProofTrace trace = new ProofTrace("java.field:p.U#t", "java.method:p.T#a()", "gen-1", "FRESH", "proof",
                List.of(path), null, List.of(e1, e2), false, List.of());

        List<Map<String, Object>> paths = (List<Map<String, Object>>) ExplainRelatedTool.toPayload(trace)
                .get("paths");
        List<Map<String, Object>> hops = (List<Map<String, Object>>) paths.get(0).get("hops");

        assertThat(hops.get(0)).containsEntry("linkSites", List.of("field"));
        assertThat(hops.get(1)).doesNotContainKey("linkSites");
    }
}
