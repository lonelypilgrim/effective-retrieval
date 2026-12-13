package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.structural.Cardinality;
import io.effective.retrieval.core.api.model.structural.MatchStyle;
import io.effective.retrieval.core.api.model.structural.StructuralAttribute;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 505 (SC-001, plan D3): over a synthetic {@code com.acme} index, every resolved row's
 * {@code location} equals, key for key, the {@code location} that {@code search_artifacts} serves for
 * the same artifact id. Both are read from the served JSON, so neither side re-derives the other.
 * The lines are fixed by the fixture and asserted as values too.
 */
class ResolveSymbolLocationIndexTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String GENERATION = "gen-505";
    private static final String SERVICE = "src/main/java/com/acme/OrderService.java";

    @TempDir
    Path projectRoot;

    private ResolveSymbolTool resolve;
    private SearchArtifactsTool search;

    @BeforeEach
    void index() {
        List<Artifact> artifacts = List.of(
                artifact("java.class:com.acme.OrderService", "java.class", "OrderService", "com.acme.OrderService",
                        SERVICE, 3, 40, Map.of()),
                artifact("java.method:com.acme.OrderService#place(Order)", "java.method", "place",
                        "com.acme.OrderService#place(Order)", SERVICE, 12, 20,
                        Map.of("containingType", "com.acme.OrderService")),
                artifact("java.method:com.acme.OrderService#place(Order,int)", "java.method", "place",
                        "com.acme.OrderService#place(Order,int)", SERVICE, 22, 31,
                        Map.of("containingType", "com.acme.OrderService")),
                artifact("java.field:com.acme.OrderService#clock", "java.field", "clock",
                        "com.acme.OrderService#clock", SERVICE, 7, 7, Map.of()),
                artifact("mybatis.statement:com.acme.OrderMapper.findOrder", "mybatis.statement", "findOrder",
                        "com.acme.OrderMapper.findOrder", "src/main/resources/com/acme/OrderMapper.xml", 5, 9,
                        Map.of()),
                // Final gate (Opus r1): a non-Java artifact whose evidence has no line, so the stored
                // coordinate is FILE_ONLY and the row must carry the path with no line keys.
                artifact("properties.file:com/acme/order.properties", "properties.file", "orderSettings",
                        "com/acme/order.properties", "src/main/resources/com/acme/order.properties", null, null,
                        Map.of()));
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.setStructuralAttributeProjection(Map.of("java.method", List.of(new StructuralAttribute(
                "java.method", "containingType", Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT))));
        lucene.index(artifacts, GENERATION);
        RetrievalService service = new RetrievalService(null, lucene, new GraphTraversalService(),
                new GraphSnapshotStore(), new IndexingManifestStore(), projectRoot);
        McpRetrievalFacade facade = new McpRetrievalFacade(service);
        resolve = new ResolveSymbolTool(facade);
        search = new SearchArtifactsTool(facade);
    }

    @Test
    void uniqueRowsCarryTheLocationSearchServes() throws Exception {
        assertLocation("com.acme.OrderService", "java.class:com.acme.OrderService",
                List.of("path=" + SERVICE, "startLine=3", "endLine=40"));
        assertLocation("clock", "java.field:com.acme.OrderService#clock",
                List.of("path=" + SERVICE, "startLine=7", "endLine=7"));
        // A dotted lowercase tail parses as a member form (SymbolNameForm), so the non-Java statement is
        // resolved by its simple name, which is unique in this fixture.
        assertLocation("findOrder", "mybatis.statement:com.acme.OrderMapper.findOrder",
                List.of("path=src/main/resources/com/acme/OrderMapper.xml", "startLine=5", "endLine=9"));
        assertLocation("orderSettings", "properties.file:com/acme/order.properties",
                List.of("path=src/main/resources/com/acme/order.properties"));
        JsonNode fileOnly = JSON.readTree(ResponseJson.toJson(resolve.handle(Map.of("name", "orderSettings"))))
                .path("unique").path("location");
        assertThat(fileOnly.path("rangePrecision").asText()).isEqualTo("FILE_ONLY");
    }

    @Test
    void candidateRowsEachCarryTheirOwnLocation() throws Exception {
        JsonNode payload = JSON.readTree(ResponseJson.toJson(resolve.handle(Map.of("name", "OrderService#place"))));

        assertThat(payload.has("candidates")).isTrue();
        Map<String, List<String>> byId = new LinkedHashMap<>();
        for (JsonNode row : payload.get("candidates")) {
            byId.put(row.get("artifactId").asText(), lines(row.get("location")));
            assertThat(location(row.get("location"))).isEqualTo(searchLocation(row.get("name").asText(),
                    row.get("artifactId").asText()));
        }
        assertThat(byId).containsExactlyInAnyOrderEntriesOf(Map.of(
                "java.method:com.acme.OrderService#place(Order)", List.of("path=" + SERVICE, "startLine=12", "endLine=20"),
                "java.method:com.acme.OrderService#place(Order,int)",
                List.of("path=" + SERVICE, "startLine=22", "endLine=31")));
    }

    private void assertLocation(String name, String id, List<String> expectedLines) throws Exception {
        JsonNode payload = JSON.readTree(ResponseJson.toJson(resolve.handle(Map.of("name", name))));
        JsonNode row = payload.get("unique");
        assertThat(row).as("unique row for %s", name).isNotNull();
        assertThat(row.get("artifactId").asText()).isEqualTo(id);
        assertThat(lines(row.get("location"))).isEqualTo(expectedLines);
        assertThat(location(row.get("location"))).isEqualTo(searchLocation(row.get("name").asText(), id));
    }

    /** The served search_artifacts location for {@code id}, restored with the dataDefaults rule. */
    private Map<String, Object> searchLocation(String query, String id) throws Exception {
        Object served = SearchArtifactsTool.toPayload(search.handle(Map.of("query", query, "maxResults", 50,
                "deliveryPolicy", "direct")), DetailLevel.STANDARD, false);
        JsonNode page = JSON.readTree(ResponseJson.toJson(served));
        Map<String, Object> defaults = page.path("dataDefaults").has("location")
                ? location(page.path("dataDefaults").get("location")) : Map.of();
        for (JsonNode row : page.path("data")) {
            if (row.path("id").asText().equals(id)) {
                Map<String, Object> restored = new LinkedHashMap<>(defaults);
                restored.putAll(location(row.path("location")));
                return restored;
            }
        }
        throw new AssertionError("search for '" + query + "' did not serve " + id + ": " + page);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> location(JsonNode node) {
        return node == null || node.isMissingNode() ? Map.of() : JSON.convertValue(node, LinkedHashMap.class);
    }

    private static List<String> lines(JsonNode location) {
        List<String> out = new ArrayList<>();
        for (String key : List.of("path", "startLine", "endLine")) {
            if (location.has(key)) {
                out.add(key + "=" + location.get(key).asText());
            }
        }
        return out;
    }

    private static Artifact artifact(String id, String kind, String name, String qn, String path, Integer start, Integer end,
            Map<String, Object> fields) {
        Evidence evidence = new Evidence("fixture", path, start, end, "", "fixture", Confidence.EXACT);
        return new Artifact(id, kind, "acme", name, qn, name + " summary", name, path, fields, "fixture", GENERATION,
                List.of(evidence));
    }
}
