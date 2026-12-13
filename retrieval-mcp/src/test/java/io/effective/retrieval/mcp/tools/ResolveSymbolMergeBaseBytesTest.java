package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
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
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 505 (SC-002, T002/T009): over one synthetic {@code com.acme} index, every panel case's served
 * bytes with {@code location} removed from the rows and from {@code candidatesDefaults} (an emptied
 * defaults object dropped) equal the merge base's bytes.
 *
 * <p>The merge-base bytes in {@code src/test/resources/resolve505/} were captured by running THIS class
 * against the merge base's production code ({@code db7f2a7f6}) with {@code -Der505.capture=<dir>}, so
 * none is hand-written. The capture recipe is {@code specs/505-resolve-symbol-location/measurement/capture505.sh}.
 */
class ResolveSymbolMergeBaseBytesTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String GENERATION = "gen-505-panel";
    private static final String SERVICE = "src/main/java/com/acme/OrderService.java";

    @TempDir
    Path projectRoot;

    /** The panel: case name → request. Blank-name reject is handled before the service. */
    private static Map<String, Map<String, Object>> panel() {
        Map<String, Map<String, Object>> cases = new LinkedHashMap<>();
        cases.put("unique", Map.of("name", "com.acme.OrderService"));
        cases.put("candidates-2", Map.of("name", "OrderService#place"));
        cases.put("candidates-9", Map.of("name", "handle"));
        cases.put("none", Map.of("name", "com.acme.Missing"));
        cases.put("limit-clamp", Map.of("name", "com.acme.OrderService", "limit", 0));
        cases.put("limit-ceiling", Map.of("name", "handle", "limit", 200));
        return cases;
    }

    @Test
    void everyPanelCaseEqualsTheMergeBaseBytesOnceLocationIsRemoved() throws Exception {
        ResolveSymbolTool tool = new ResolveSymbolTool(new McpRetrievalFacade(service()));
        Map<String, String> served = new LinkedHashMap<>();
        panel().forEach((name, input) -> served.put(name, ResponseJson.toJson(tool.handle(input))));
        served.put("blank-reject", ResponseJson.toJson(ResolveSymbolTool.parse(Map.of("name", " ")).reject()));

        String capture = System.getProperty("er505.capture");
        if (capture != null) {
            Path dir = Files.createDirectories(Path.of(capture));
            for (Map.Entry<String, String> e : served.entrySet()) {
                Files.writeString(dir.resolve(e.getKey() + ".json"), e.getValue(), StandardCharsets.UTF_8);
            }
            return;
        }
        // Non-vacuity: the post side really carries the new key where rows exist.
        assertThat(served.get("unique")).contains("\"location\":{\"path\":\"" + SERVICE + "\",\"startLine\":3,");
        assertThat(JSON.readTree(served.get("candidates-9")).path("candidatesDefaults").has("location")).isTrue();
        for (Map.Entry<String, String> e : served.entrySet()) {
            if (!"none".equals(e.getKey())) {
                assertThat(stripLocation(e.getValue())).as(e.getKey()).isEqualTo(mergeBase(e.getKey()));
            }
        }
        // NONE and reject carry no row, so they are identical without stripping. Feature 507 (FR-003) moved
        // this pin by construction: a checked absence now leads with noExactMatch, and that is the whole delta.
        assertThat(served.get("none")).isEqualTo(mergeBase("none").replaceFirst("^\\{", "{\"noExactMatch\":true,"));
        assertThat(served.get("blank-reject")).isEqualTo(mergeBase("blank-reject"));
    }

    private RetrievalService service() {
        List<Artifact> artifacts = new ArrayList<>();
        artifacts.add(artifact("java.class:com.acme.OrderService", "java.class", "OrderService",
                "com.acme.OrderService", SERVICE, 3, 40, Map.of()));
        artifacts.add(artifact("java.method:com.acme.OrderService#place(Order)", "java.method", "place",
                "com.acme.OrderService#place(Order)", SERVICE, 12, 20, Map.of("containingType", "com.acme.OrderService")));
        artifacts.add(artifact("java.method:com.acme.OrderService#place(Order,int)", "java.method", "place",
                "com.acme.OrderService#place(Order,int)", SERVICE, 22, 31,
                Map.of("containingType", "com.acme.OrderService")));
        for (int i = 0; i < 9; i++) {
            String type = "com.acme.handler.Handler" + i;
            String path = "src/main/java/com/acme/handler/Handler" + i + ".java";
            artifacts.add(artifact("java.method:" + type + "#handle()", "java.method", "handle", type + "#handle()",
                    path, 5 + i, 9 + i, Map.of("containingType", type)));
        }
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.setStructuralAttributeProjection(Map.of("java.method", List.of(new StructuralAttribute(
                "java.method", "containingType", Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT))));
        lucene.index(artifacts, GENERATION);
        return new RetrievalService(null, lucene, new GraphTraversalService(), new GraphSnapshotStore(),
                new IndexingManifestStore(), projectRoot);
    }

    private static String mergeBase(String name) throws Exception {
        try (InputStream in = ResolveSymbolMergeBaseBytesTest.class.getResourceAsStream("/resolve505/" + name + ".json")) {
            assertThat(in).as("captured merge-base bytes for %s", name).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** Spec US2 scenario 1: drop {@code location} from rows and from {@code candidatesDefaults}. */
    static String stripLocation(String json) throws Exception {
        JsonNode node = JSON.readTree(json);
        if (!node.isObject()) {
            return json;
        }
        ObjectNode root = (ObjectNode) node;
        if (root.path("unique").isObject()) {
            ((ObjectNode) root.get("unique")).remove("location");
        }
        if (root.path("candidates").isArray()) {
            root.get("candidates").forEach(row -> ((ObjectNode) row).remove("location"));
        }
        if (root.path("candidatesDefaults").isObject()) {
            ObjectNode defaults = (ObjectNode) root.get("candidatesDefaults");
            defaults.remove("location");
            if (defaults.isEmpty()) {
                root.remove("candidatesDefaults");
            }
        }
        return JSON.writeValueAsString(root);
    }

    private static Artifact artifact(String id, String kind, String name, String qn, String path, int start, int end,
            Map<String, Object> fields) {
        Evidence evidence = new Evidence("fixture", path, start, end, "", "fixture", Confidence.EXACT);
        return new Artifact(id, kind, "acme", name, qn, name + " summary", name, path, fields, "fixture", GENERATION,
                List.of(evidence));
    }
}
