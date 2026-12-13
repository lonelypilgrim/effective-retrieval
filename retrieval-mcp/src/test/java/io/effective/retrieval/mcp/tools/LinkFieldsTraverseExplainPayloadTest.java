package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.context.EvidenceRecord;
import io.effective.retrieval.core.runtime.explain.ProofHop;
import io.effective.retrieval.core.runtime.explain.ProofPath;
import io.effective.retrieval.core.runtime.explain.ProofTrace;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.render.TraverseRenderer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 529 (FR-004, FR-005, US2 AS1–AS3): {@code traverse} path rows carry {@code linkFields} parallel to
 * {@code linkTypes} (after 490's {@code linkSites}) only when an edge projected; in path mode the hop an edge leads to
 * carries that edge's object; {@code explain_related} proof hops carry it after {@code linkSites}. Rows, paths and
 * hops without fields keep their bytes.
 */
class LinkFieldsTraverseExplainPayloadTest {

    private static final String CALLER = "java.method:c.Other#x()";
    private static final String CLIENT = "java.method:c.LoanClient#get()";
    private static final String ENDPOINT = "java.method:s.LoanApi#get()";
    private static final String FEIGN = "acme.feign.invokes";

    private static Map<String, Object> ordered(Object... keyValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            map.put((String) keyValues[i], keyValues[i + 1]);
        }
        return map;
    }

    private static final Map<String, Object> FIELDS = ordered("verb", "GET", "clientPath", "/loans/{id}",
            "matchedPattern", "/loans/{id}");

    private static RetrievalService.TraverseResult traverse(RetrievalService.TraversePath... paths) {
        return new RetrievalService.TraverseResult("FRESH", List.of(paths), false, List.of(), null, Map.of(),
                Map.of(), Set.of());
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> data(RetrievalService.TraverseResult result) {
        return (List<Map<String, Object>>) TraverseRenderer.toPayload(result, null).get("data");
    }

    @Test
    void aPathRowCarriesTheParallelListAfterLinkSitesOnlyWhenAnEdgeProjected() {
        RetrievalService.TraversePath fielded = new RetrievalService.TraversePath(List.of(CALLER, CLIENT, ENDPOINT),
                List.of("calls", FEIGN), 2, 0.8, List.of(), List.of(), List.of(List.of(), List.of("field")),
                List.of(Map.of(), FIELDS));
        RetrievalService.TraversePath plain = new RetrievalService.TraversePath(List.of(CALLER, CLIENT),
                List.of("calls"), 1, 1.0);

        List<Map<String, Object>> rows = data(traverse(fielded, plain));

        assertThat(rows.get(0)).containsEntry("linkFields", List.of(Map.of(), FIELDS));
        List<String> keys = new ArrayList<>(rows.get(0).keySet());
        assertThat(keys.indexOf("linkFields")).isEqualTo(keys.indexOf("linkSites") + 1);
        assertThat(rows.get(1)).doesNotContainKey("linkFields");
    }

    @Test
    void aPathWithoutFieldsServesTheSameBytesAsBefore() {
        RetrievalService.TraversePath before = new RetrievalService.TraversePath(List.of(CALLER, CLIENT),
                List.of("calls"), 1, 1.0, List.of("src/Other.java:3", "src/LoanClient.java:7"),
                List.of("calls get"), null);
        RetrievalService.TraversePath after = new RetrievalService.TraversePath(List.of(CALLER, CLIENT),
                List.of("calls"), 1, 1.0, List.of("src/Other.java:3", "src/LoanClient.java:7"),
                List.of("calls get"), null, null);

        assertThat(ResponseJson.toJson(TraverseRenderer.toPayload(traverse(after), null)))
                .isEqualTo(ResponseJson.toJson(TraverseRenderer.toPayload(traverse(before), null)));
    }

    @Test
    @SuppressWarnings("unchecked")
    void inPathModeTheHopAProjectedEdgeLeadsToCarriesItsObject() {
        RetrievalService.TraversePath single = new RetrievalService.TraversePath(List.of(CALLER, CLIENT, ENDPOINT),
                List.of("calls", FEIGN), 2, 0.8,
                List.of("src/Other.java:3", "src/LoanClient.java:7", "src/LoanApi.java:12"),
                List.of("calls get", "Feign request line GET /loans/{id}"), null, List.of(Map.of(), FIELDS));

        List<Map<String, Object>> hops = (List<Map<String, Object>>) data(traverse(single)).getFirst().get("hops");

        assertThat(hops).hasSize(3);
        assertThat(hops.get(0)).doesNotContainKey("linkFields");
        assertThat(hops.get(1)).doesNotContainKey("linkFields");
        assertThat(hops.get(2)).containsEntry("linkFields", FIELDS);
        assertThat(new ArrayList<>(hops.get(2).keySet())).containsExactly("artifactId", "sourceLocation",
                "linkType", "linkReason", "linkFields");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aProofHopCarriesLinkFieldsAfterLinkSitesOnlyWhenItsLinkHasThem() {
        ProofHop fielded = new ProofHop(CLIENT, FEIGN, ENDPOINT, "INFERRED", null, null, false, List.of("ev-1"),
                null, null, List.of("field"), FIELDS);
        ProofHop plain = new ProofHop(CALLER, "calls", CLIENT, "EXACT", null, null, false, List.of("ev-2"));
        ProofPath path = new ProofPath(List.of(plain, fielded), 2, "INFERRED", Map.of("EXACT", 1, "INFERRED", 1),
                0.8);
        EvidenceRecord e1 = new EvidenceRecord("ev-1", CLIENT, "src/LoanClient.java", 7, 7, FEIGN, "INFERRED",
                "acme", null, null);
        EvidenceRecord e2 = new EvidenceRecord("ev-2", CALLER, "src/Other.java", 3, 3, "calls", "EXACT", "acme",
                null, null);
        ProofTrace trace = new ProofTrace(CALLER, ENDPOINT, "gen-1", "FRESH", "proof", List.of(path), null,
                List.of(e1, e2), false, List.of());

        List<Map<String, Object>> paths = (List<Map<String, Object>>) ExplainRelatedTool.toPayload(trace)
                .get("paths");
        List<Map<String, Object>> hops = (List<Map<String, Object>>) paths.get(0).get("hops");

        assertThat(hops.get(1)).containsEntry("linkFields", FIELDS);
        List<String> keys = new ArrayList<>(hops.get(1).keySet());
        assertThat(keys.indexOf("linkFields")).isEqualTo(keys.indexOf("linkSites") + 1);
        assertThat(hops.get(0)).doesNotContainKey("linkFields");
    }

    @Test
    void aProofHopWithoutFieldsServesTheSameBytesAsBefore() {
        ProofHop before = new ProofHop(CALLER, "calls", CLIENT, "EXACT", null, null, false, List.of("ev-2"), null,
                null, List.of("field"));
        ProofHop after = new ProofHop(CALLER, "calls", CLIENT, "EXACT", null, null, false, List.of("ev-2"), null,
                null, List.of("field"), Map.of());
        EvidenceRecord e2 = new EvidenceRecord("ev-2", CALLER, "src/Other.java", 3, 3, "calls", "EXACT", "acme",
                null, null);

        assertThat(json(after, e2)).isEqualTo(json(before, e2));
    }

    private static String json(ProofHop hop, EvidenceRecord evidence) {
        ProofPath path = new ProofPath(List.of(hop), 1, "EXACT", Map.of("EXACT", 1), 1.0);
        return ResponseJson.toJson(ExplainRelatedTool.toPayload(new ProofTrace(CALLER, CLIENT, "gen-1", "FRESH",
                "proof", List.of(path), null, List.of(evidence), false, List.of())));
    }
}
