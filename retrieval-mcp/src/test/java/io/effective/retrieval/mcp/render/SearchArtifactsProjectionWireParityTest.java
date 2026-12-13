package io.effective.retrieval.mcp.render;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.McpServerMain;
import io.effective.retrieval.mcp.McpToolGateway;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 083 (Gate-2 I-2): drives the REGISTERED MCP {@code search_artifacts} handler through the default
 * gateway and serializes the ACTUAL JSON wire payload in BOTH projections. This is the test that would have
 * caught C1 (FULL returning the raw record so Jackson emitted {@code responseSizeBytes} and an undeclared
 * key that diverged from CONCISE and from the schema).
 *
 * <p>Asserts (D-impl-2 / I1 / FR-006):
 * <ul>
 *   <li>FULL JSON differs from CONCISE JSON ONLY by the 3 trimmed keys
 *       (explanation/matchedFields/matchedTokens), per result entry;</li>
 *   <li>FULL JSON carries {@code pageInfo.byteEstimate} and contains NO {@code responseSizeBytes} key
 *       anywhere (one byte number, not two divergent ones);</li>
 *   <li>both projections structurally conform to {@code search_artifacts.schema.json}: every required
 *       output key is present and no top-level key outside the declared output properties leaks.</li>
 * </ul>
 */
class SearchArtifactsProjectionWireParityTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Set<String> TRIMMED_KEYS = Set.of("explanation", "matchedFields", "matchedTokens");

    @TempDir
    java.nio.file.Path projectRoot;

    @Test
    void fullAndConciseWireJsonDifferOnlyByTheThreeTrimmedKeys() {
        McpToolGateway gateway = gatewayWithIndexedFixture();

        JsonNode full = serialize(gateway, "full");
        JsonNode concise = serialize(gateway, "standard");

        // Top-level key sets are identical (no responseSizeBytes split, no key-ordering/presence divergence).
        assertThat(topLevelKeys(concise)).isEqualTo(topLevelKeys(full));

        // The full payload has results to compare (otherwise the per-entry trim is vacuous).
        assertThat(full.path("data").isArray()).isTrue();
        assertThat(full.path("data")).isNotEmpty();
        assertThat(concise.path("data").size()).isEqualTo(full.path("data").size());

        // Per result entry: removing the 3 trimmed keys from FULL yields exactly the CONCISE entry, and
        // CONCISE must NOT contain any of the 3 trimmed keys.
        for (int i = 0; i < full.path("data").size(); i++) {
            ObjectNode fullEntry = ((ObjectNode) full.path("data").get(i)).deepCopy();
            ObjectNode conciseEntry = (ObjectNode) concise.path("data").get(i);
            for (String trimmed : TRIMMED_KEYS) {
                assertThat(fullEntry.has(trimmed))
                        .as("FULL entry must carry the presentation key " + trimmed).isTrue();
                assertThat(conciseEntry.has(trimmed))
                        .as("CONCISE entry must OMIT the presentation key " + trimmed).isFalse();
            }
            fullEntry.remove(TRIMMED_KEYS);
            assertThat(conciseEntry).isEqualTo(fullEntry);
        }
    }

    @Test
    void fullWireJsonCarriesPageInfoByteEstimateAndNoResponseSizeBytes() {
        McpToolGateway gateway = gatewayWithIndexedFixture();
        JsonNode full = serialize(gateway, "full");

        assertThat(full.path("pageInfo").isObject()).isTrue();
        assertThat(full.path("pageInfo").has("byteEstimate")).isTrue();
        assertThat(full.path("pageInfo").path("byteEstimate").isInt()).isTrue();
        // The C1 regression: the record's responseSizeBytes must NOT leak anywhere in the FULL wire JSON.
        assertThat(containsKeyAnywhere(full, "responseSizeBytes"))
                .as("FULL search JSON must not emit responseSizeBytes (single byte number = pageInfo.byteEstimate)")
                .isFalse();
    }

    @Test
    void bothProjectionsConformToSearchArtifactsOutputSchema() throws Exception {
        McpToolGateway gateway = gatewayWithIndexedFixture();
        JsonNode schema = JSON.readTree(SearchArtifactsProjectionWireParityTest.class.getResourceAsStream(
                "/mcp/tools/search_artifacts.schema.json"));
        // 187: a direct payload conforms to the DIRECT branch (oneOf[0]); oneOf[1] is the
        // deferred-delivery envelope (returned only when over-threshold + auto/defer).
        JsonNode outputSchema = schema.path("outputSchema").path("oneOf").path(0);

        Set<String> required = toStringSet(outputSchema.path("required"));
        Set<String> declared = fieldNames(outputSchema.path("properties"));
        // responseSizeBytes is intentionally NOT a declared output property (083 removed it).
        assertThat(declared).doesNotContain("responseSizeBytes");
        assertThat(required).contains("pageInfo").doesNotContain("responseSizeBytes");

        for (String projection : List.of("full", "standard")) {
            JsonNode payload = serialize(gateway, projection);
            Set<String> keys = topLevelKeys(payload);
            assertThat(keys)
                    .as(projection + " payload must contain every required output key")
                    .containsAll(required);
            assertThat(declared)
                    .as(projection + " payload must not introduce top-level keys outside the schema")
                    .containsAll(keys);
        }
    }

    private JsonNode serialize(McpToolGateway gateway, String projection) {
        Object result = gateway.invoke("search_artifacts", Map.of(
                "query", "Order", "kind", "java.class", "module", "orders", "detailLevel", projection));
        return JSON.valueToTree(result);
    }

    private static Set<String> topLevelKeys(JsonNode node) {
        return fieldNames(node);
    }

    private static Set<String> fieldNames(JsonNode node) {
        Set<String> names = new TreeSet<>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }

    private static Set<String> toStringSet(JsonNode array) {
        Set<String> values = new TreeSet<>();
        for (JsonNode element : array) {
            values.add(element.asText());
        }
        return values;
    }

    private static boolean containsKeyAnywhere(JsonNode node, String key) {
        if (node.isObject()) {
            Iterator<String> names = node.fieldNames();
            List<String> snapshot = new ArrayList<>();
            names.forEachRemaining(snapshot::add);
            for (String name : snapshot) {
                if (name.equals(key) || containsKeyAnywhere(node.get(name), key)) {
                    return true;
                }
            }
        } else if (node.isArray()) {
            for (JsonNode element : node) {
                if (containsKeyAnywhere(element, key)) {
                    return true;
                }
            }
        }
        return false;
    }

    private McpToolGateway gatewayWithIndexedFixture() {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        Evidence ev = new Evidence("parity-test", "src/OrderService.java", 1, 5,
                "OrderService", "fixture", Confidence.EXACT);
        Artifact orderService = new Artifact("java.class:com.example.OrderService",
                "java.class", "orders", "OrderService", "com.example.OrderService",
                "summary", "OrderService text body",
                "src/OrderService.java:L1-L5", Map.of(), "parity-test", "g1", List.of(ev));
        lucene.index(List.of(orderService), "g1");
        RetrievalService service = new RetrievalService(null, lucene, new GraphTraversalService(),
                new GraphSnapshotStore(), new IndexingManifestStore(), projectRoot);
        return invokeGatewayFactory(new McpRetrievalFacade(service));
    }

    private static McpToolGateway invokeGatewayFactory(McpRetrievalFacade facade) {
        try {
            var m = McpServerMain.class.getDeclaredMethod("gateway", McpRetrievalFacade.class);
            m.setAccessible(true);
            return (McpToolGateway) m.invoke(null, facade);
        } catch (Exception ex) {
            throw new RuntimeException(ex);
        }
    }
}
