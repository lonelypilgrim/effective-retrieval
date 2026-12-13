package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.source.SourceContentSearchService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.tools.GetTestCoverageTool;
import io.effective.retrieval.mcp.tools.ImpactTool;
import io.effective.retrieval.mcp.tools.SearchSourceTool;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 179 (T043 / US5 / FR-038): the {@code projection} → {@code detailLevel} migration on the
 * MCP tools.
 *
 * <ul>
 *   <li>Each tool accepts {@code detailLevel=summary|standard|full}; an unknown value is rejected.</li>
 *   <li>The schema default equals the code default equals {@code standard} for {@code search_artifacts}
 *       (US5-3 — the legacy code-CONCISE-vs-schema-full mismatch is resolved).</li>
 *   <li>The removed {@code projection}/{@code projection_mode} keys are no longer READ — passing them
 *       does not change the served bytes (the absent-arg STANDARD default applies).</li>
 *   <li><b>FIX 1</b> — absent-{@code detailLevel} served bytes are UNCHANGED for the FOUR migrated
 *       non-search tools ({@code impact}, {@code search_source}, {@code assemble_fix_context},
 *       {@code get_test_coverage}): the parse default moved FULL→STANDARD for these, but each parses
 *       detailLevel to VALIDATE only, so absent==standard==full byte-for-byte (the drift guard).</li>
 * </ul>
 */
class DetailLevelMigrationTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir
    Path projectRoot;

    // ---------- US5-3: schema default == code default == STANDARD (search_artifacts) ----------

    @Test
    void searchArtifactsSchemaDefaultEqualsCodeDefaultStandard() throws Exception {
        JsonNode schema = JSON.readTree(DetailLevelMigrationTest.class.getResourceAsStream(
                "/mcp/tools/search_artifacts.schema.json"));
        JsonNode detailLevel = schema.path("inputSchema").path("properties").path("detailLevel");
        assertThat(detailLevel.path("default").asText()).isEqualTo("standard");
        assertThat(toStringList(detailLevel.path("enum")))
                .containsExactly("summary", "standard", "full");
        // The legacy 'projection' key is gone from the schema.
        assertThat(schema.path("inputSchema").path("properties").has("projection")).isFalse();
        // Code default (DetailLevel.parse(null)) is STANDARD.
        assertThat(DetailLevel.parse(null)).isEqualTo(DetailLevel.STANDARD);
    }

    @Test
    void everyMigratedSchemaCarriesStandardDefaultAndNoProjectionKey() throws Exception {
        for (String tool : List.of("search_artifacts", "search_source", "impact",
                "assemble_fix_context", "get_test_coverage")) {
            JsonNode schema = JSON.readTree(DetailLevelMigrationTest.class.getResourceAsStream(
                    "/mcp/tools/" + tool + ".schema.json"));
            JsonNode props = schema.path("inputSchema").path("properties");
            assertThat(props.has("projection")).as(tool + " must not declare projection").isFalse();
            assertThat(props.path("detailLevel").path("default").asText())
                    .as(tool + " detailLevel default").isEqualTo("standard");
        }
    }

    // ---------- FIX 1: absent-detailLevel served bytes UNCHANGED (4 non-search tools) ----------

    @Test
    void impactAbsentDetailLevelBytesEqualStandardAndFull() {
        ImpactTool tool = new ImpactTool(new McpRetrievalFacade(impactService()));
        Map<String, Object> base = new HashMap<>();
        base.put("artifactId", "db.table:orders");

        String absent = ResponseJson.toJson(ImpactTool.toPayload(tool.handle(base)));
        String standard = ResponseJson.toJson(ImpactTool.toPayload(tool.handle(withLevel(base, "standard"))));
        String full = ResponseJson.toJson(ImpactTool.toPayload(tool.handle(withLevel(base, "full"))));

        assertThat(absent).isEqualTo(standard);
        assertThat(absent).isEqualTo(full);
    }

    @Test
    void searchSourceAbsentDetailLevelBytesEqualStandardAndFull() throws IOException {
        write("src/A.java", "class A { void widget() {} }");
        SearchSourceTool tool = new SearchSourceTool(new SourceContentSearchService());
        Map<String, Object> base = new HashMap<>();
        base.put("query", "widget");
        base.put("projectRoot", projectRoot.toString());

        String absent = ResponseJson.toJson(tool.handle(base));
        String standard = ResponseJson.toJson(tool.handle(withLevel(base, "standard")));
        String full = ResponseJson.toJson(tool.handle(withLevel(base, "full")));

        assertThat(absent).isEqualTo(standard);
        assertThat(absent).isEqualTo(full);
    }

    @Test
    void getTestCoverageAbsentDetailLevelBytesEqualStandardAndFull() {
        GetTestCoverageTool tool = new GetTestCoverageTool(new McpRetrievalFacade(coverageService()));
        Map<String, Object> base = new HashMap<>();
        base.put("artifactId", "test.junit.method:com.example.orders.OrderServiceTest#shouldSave");

        String absent = ResponseJson.toJson(tool.handle(base));
        String standard = ResponseJson.toJson(tool.handle(withLevel(base, "standard")));
        String full = ResponseJson.toJson(tool.handle(withLevel(base, "full")));

        assertThat(absent).isEqualTo(standard);
        assertThat(absent).isEqualTo(full);
    }

    @Test
    void assembleFixContextAbsentDetailLevelBytesEqualStandardAndFull() {
        io.effective.retrieval.mcp.tools.AssembleFixContextTool tool =
                new io.effective.retrieval.mcp.tools.AssembleFixContextTool(
                        new McpRetrievalFacade(coverageService()));
        Map<String, Object> base = new HashMap<>();
        base.put("artifactId", "java.method:com.example.orders.OrderServiceImpl#save()");
        base.put("projectRoot", projectRoot.toString());

        String absent = ResponseJson.toJson(tool.handle(base));
        String standard = ResponseJson.toJson(tool.handle(withLevel(base, "standard")));
        String full = ResponseJson.toJson(tool.handle(withLevel(base, "full")));

        assertThat(absent).isEqualTo(standard);
        assertThat(absent).isEqualTo(full);
    }

    // ---------- removed projection key is no longer READ (ignored, not honored) ----------

    @Test
    void legacyProjectionKeyIsIgnoredAndDoesNotChangeServedBytes() throws IOException {
        write("src/A.java", "class A { void widget() {} }");
        SearchSourceTool tool = new SearchSourceTool(new SourceContentSearchService());
        Map<String, Object> base = new HashMap<>();
        base.put("query", "widget");
        base.put("projectRoot", projectRoot.toString());

        String absent = ResponseJson.toJson(tool.handle(base));
        // A stale 'projection=full' key must NOT be honored (it is no longer read) — served bytes unchanged.
        Map<String, Object> withProjection = new HashMap<>(base);
        withProjection.put("projection", "full");
        String withStaleProjection = ResponseJson.toJson(tool.handle(withProjection));

        assertThat(withStaleProjection).isEqualTo(absent);
    }

    // ---------- unknown detailLevel rejected on each migrated tool ----------

    @Test
    void unknownDetailLevelRejectedOnEveryMigratedTool() {
        ImpactTool impact = new ImpactTool(new McpRetrievalFacade(impactService()));
        assertThatThrownBy(() -> impact.handle(Map.of("artifactId", "db.table:orders", "detailLevel", "brief")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("detailLevel");

        GetTestCoverageTool coverage = new GetTestCoverageTool(new McpRetrievalFacade(coverageService()));
        assertThatThrownBy(() -> coverage.handle(Map.of("artifactId", "x", "detailLevel", "verbose")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("detailLevel");
    }

    // ====== fixtures ======

    private static Map<String, Object> withLevel(Map<String, Object> base, String level) {
        Map<String, Object> copy = new HashMap<>(base);
        copy.put("detailLevel", level);
        return copy;
    }

    private static List<String> toStringList(JsonNode array) {
        java.util.ArrayList<String> values = new java.util.ArrayList<>();
        array.forEach(n -> values.add(n.asText()));
        return values;
    }

    private RetrievalService impactService() {
        String table = "db.table:orders";
        String impl = "java.method:com.example.orders.OrderServiceImpl#save()";
        List<Artifact> artifacts = List.of(
                artifact(table, "db.table", "orders", table),
                artifact(impl, "java.method", "save", impl));
        List<Link> links = List.of(link(impl, table, "reads_from"));
        return service(artifacts, links);
    }

    private RetrievalService coverageService() {
        String impl = "java.method:com.example.orders.OrderServiceImpl#save()";
        String implClass = "java.class:com.example.orders.OrderServiceImpl";
        String test = "test.junit.method:com.example.orders.OrderServiceTest#shouldSave";
        String testSib = "java.method:com.example.orders.OrderServiceTest#shouldSave()";
        List<Artifact> artifacts = List.of(
                artifact(impl, "java.method", "save", impl),
                artifact(implClass, "java.class", "OrderServiceImpl", implClass),
                artifact(test, "test.junit.method", "shouldSave", test),
                artifact(testSib, "java.method", "shouldSave", testSib));
        List<Link> links = List.of(
                link(implClass, impl, "declares"),
                link(test, testSib, "same_method_as"),
                link(testSib, impl, "calls"));
        return service(artifacts, links);
    }

    private RetrievalService service(List<Artifact> artifacts, List<Link> links) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, "generation-1");
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build("generation-1", "generation-1", artifacts, links));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot), new IndexingManifest("generation-1",
                artifacts.size(), Map.of(), List.of(), List.of(), "2026-05-17T08:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore,
                projectRoot);
    }

    private Artifact artifact(String id, String kind, String name, String qualifiedName) {
        Evidence ev = new Evidence("noop", "src/F.java", 1, 1, name, "f", Confidence.EXACT);
        return new Artifact(id, kind, "orders", name, qualifiedName, "summary " + name,
                name + " coverage", "src/F.java:L1-L2", Map.of(), "noop", "fixture-generation", List.of(ev));
    }

    private Link link(String sourceId, String targetId, String type) {
        Evidence ev = new Evidence("noop", "src/link.xml", 1, 1, type, "f", Confidence.EXACT);
        return new Link(sourceId + "|" + type + "|" + targetId, sourceId, targetId, type, Confidence.EXACT,
                "f", Map.of(), "noop", "fixture-generation", List.of(ev));
    }

    private void write(String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
