package io.effective.retrieval.mcp;

import static io.effective.retrieval.mcp.GraphQueryResponseBounderTest.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.tools.QueryGraphTool;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Persisted real graph -> query engine -> tool -> actual JSON-RPC content text. */
class GraphQueryResponseServedTest {
    private static final int LIMIT = 65_536;
    private static final String ROOT = "java.class:Root";
    @TempDir Path root;
    private final List<LuceneArtifactSearch> indexes = new ArrayList<>();

    @AfterEach
    void closeIndexes() { indexes.forEach(LuceneArtifactSearch::close); }

    @ParameterizedTest
    @CsvSource({"nodes,false,1000", "nodes,false,80", "buckets,false,1000", "buckets,false,80",
            "buckets,true,1000", "buckets,true,80"})
    void realNodeAndBucketQueriesRetainExactEvidenceWithinWireBound(String mode, boolean scoped, int limit) throws Exception {
        QueryGraphTool tool = tool(120, 350);
        Map<String, Object> args = args(mode, scoped, limit);
        Map<String, Object> producer = tool.handle(args);
        // Each identity/key alone is >1050 UTF-8 bytes: even 80 rows exceed 65536 after defaults.
        assertThat(bytes(ResponseJson.toJson(producer))).isGreaterThan(LIMIT);
        assertThat(producer.get("truncated")).isEqualTo(limit == 80);
        assertThat(rows(producer)).hasSize(limit == 80 ? 80 : 120);
        String text = over(tool).callText("query_graph", args);
        JsonNode out = JSON.readTree(text);
        int kept = out.path(mode).size();
        assertThat(kept).isBetween(1, rows(producer).size() - 1);
        assertPrefix(out, producer);
        assertLocalMax(out, producer, LIMIT);
        assertSize(text, LIMIT);
        assertThat(GraphQueryBoundedSchemaTest.matches(out)).isTrue();
        assertThat(out.path("truncated").asBoolean()).isTrue();
        assertThat(out.path("completeness").path("state").asText()).isEqualTo("truncated");
        assertThat(out.path("freshness").asText()).isEqualTo("FRESH");
        assertThat(out.path("mode").asText()).isEqualTo(mode);
        assertThat(out.path("expansionCount").asInt()).isEqualTo(producer.get("expansionCount"));
        assertThat(out.path("truncation").path("droppedResults").asInt()).isEqualTo(rows(producer).size() - kept);
        List<JsonNode> expanded = expanded(out);
        if (mode.equals("nodes")) {
            assertThat(expanded.get(0).path("artifactId").asText()).isEqualTo(id(0, 350));
            assertThat(expanded.get(0).path("sourceLocation").asText()).isEqualTo("src/N0.java:2");
            assertThat(expanded.get(0).path("depth").asInt()).isEqualTo(1);
        } else {
            assertThat(expanded.get(0).path("key").asText()).isEqualTo(type(0, 350));
            assertThat(expanded).allSatisfy(row -> assertThat(row.path("count").asLong()).isEqualTo(1));
        }
        if (limit == 80) {
            JsonNode engine = out.path("diagnostics").get(0);
            assertThat(engine.path("details").path("bound").asText()).isEqualTo("limit");
            assertThat(engine.path("details").path("omittedCount").asInt()).isEqualTo(40);
        } else {
            assertThat(out.path("completeness").has("posture")).isFalse();
        }
        assertThat(over(tool).callText("query_graph", args)).isEqualTo(text);
    }

    @ParameterizedTest
    @ValueSource(strings = {"unknown-key", "undeclared-edge"})
    void realOversizedRejectionsKeepTheirErrorAndSupportedRecovery(String source) throws Exception {
        QueryGraphTool tool = tool(2, 0);
        // Escaped newlines stay below the field-name limit but exceed the reply byte bound.
        Map<String, Object> args = source.equals("unknown-key") ? Map.of("\n".repeat(35_000), true)
                : Map.of("from", ROOT, "edgeTypes", List.of("undeclared" + "x".repeat(70_000)));
        Map<String, Object> producer = tool.handle(args);
        assertThat(bytes(ResponseJson.toJson(producer))).isGreaterThan(LIMIT);
        String text = over(tool).callText("query_graph", args);
        JsonNode out = JSON.readTree(text);
        assertThat(text).as("request reached tool delivery").isNotEmpty();
        assertRefusal(out, "envelope_too_large");
        assertThat(out.path("error").asText()).isEqualTo("invalid_parameters");
        assertThat(out.path("tool").asText()).isEqualTo("query_graph");
        assertThat(out.path("code").asText()).isEqualTo(source.equals("unknown-key")
                ? "graph_query.unknown_parameter" : "graph_query.undeclared_edge_type");
        for (String key : List.of("mode", "freshness", "expansionCount", "message"))
            assertThat(out.has(key)).as(key).isFalse();
        assertThat(out.path("truncation").has("droppedResults")).isFalse();
        assertThat(out.path("diagnostics").toString()).contains("Correct or remove")
                .doesNotContain("Shorten", "edgeTypes", "where");
        assertThat(GraphQueryBoundedSchemaTest.matches(out)).isTrue();
        assertSize(text, LIMIT);
    }

    @Test
    void supplementaryOversizedProducerReportsActualOriginalAndReturnedBytes() throws Exception {
        Evidence evidence = new Evidence("query-fixture", "src/Root.java", 1, 2, "call", "fixture", Confidence.EXACT);
        List<Artifact> artifacts = new ArrayList<>(List.of(artifact(ROOT, "Root", "src/Root.java:1", evidence)));
        List<Link> links = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            String id = "java.class:N" + i + "𐐀".repeat(6000);
            artifacts.add(artifact(id, "N" + i, "src/N" + i + ".java:1", evidence));
            links.add(link("edge:" + i, ROOT, id, evidence));
        }
        QueryGraphTool tool = persistedTool(artifacts, links);
        Map<String, Object> args = args("nodes", true, 10);
        Map<String, Object> producer = tool.handle(args);
        String original = ResponseJson.toJson(producer);
        assertThat(bytes(original)).isGreaterThan(LIMIT);
        String text = over(tool).callText("query_graph", args);
        JsonNode out = JSON.readTree(text);
        assertSize(text, LIMIT);
        assertThat(out.path("truncation").path("measuredOriginalSize").asInt(-1)).isEqualTo(bytes(original));
        assertPrefix(out, producer);
        assertThat(out.path("nodes").size()).isBetween(1, 2);
        assertThat(out.path("truncation").path("droppedResults").asInt()).isEqualTo(3 - out.path("nodes").size());
    }

    @Test
    void supplementaryProducerContentThatFitsIsNotRefused() throws Exception {
        Evidence evidence = new Evidence("query-fixture", "src/Root.java", 1, 2, "call", "fixture", Confidence.EXACT);
        String largeId = "java.class:" + "𐐀".repeat(6000);
        QueryGraphTool tool = persistedTool(List.of(artifact(ROOT, "Root", "src/Root.java:1", evidence),
                artifact(largeId, "Long", "src/Long.java:1", evidence)), List.of(link("one", ROOT, largeId, evidence)));
        Map<String, Object> args = args("nodes", true, 10);
        Map<String, Object> producer = tool.handle(args);
        String expected = ResponseJson.toJson(producer);
        assertThat(bytes(expected)).isLessThanOrEqualTo(LIMIT);
        assertThat(JSON.writeValueAsBytes(ResponseJson.compact(producer)).length).isGreaterThan(LIMIT);
        assertThat(JSON.readTree(expected).path("nodes").size()).isEqualTo(1);
        assertThat(over(tool).callText("query_graph", args)).isEqualTo(expected);
    }

    @Test
    void realFittingPopulatedEmptyAndRejectedQueriesKeepExactBytes() throws Exception {
        QueryGraphTool tool = tool(3, 0);
        List<Map<String, Object>> requests = List.of(args("nodes", false, 50), args("buckets", false, 50),
                Map.of("from", ROOT, "where", Map.of("module", "absent")), Map.of("bad", true));
        for (Map<String, Object> request : requests) {
            String original = ResponseJson.toJson(tool.handle(request));
            assertThat(over(tool).callText("query_graph", request)).isEqualTo(original);
            assertThat(GraphQueryBoundedSchemaTest.matches(JSON.readTree(original))).isTrue();
        }
    }

    @Test
    void oversizedNoResultsDiagnosticIsEnvelopeRefusalNotAbsence() throws Exception {
        QueryGraphTool tool = tool(2, 0);
        Map<String, Object> args = Map.of("from", ROOT, "where", Map.of("module", "x".repeat(70_000)));
        Map<String, Object> producer = tool.handle(args);
        assertThat(rows(producer)).isEmpty();
        assertThat(bytes(ResponseJson.toJson(producer))).isGreaterThan(LIMIT);
        String text = over(tool).callText("query_graph", args);
        JsonNode out = JSON.readTree(text);
        assertRefusal(out, "envelope_too_large");
        assertThat(out.path("truncation").path("droppedResults").asInt(-1)).isZero();
        assertThat(GraphQueryBoundedSchemaTest.matches(out)).isTrue();
        assertSize(text, LIMIT);
    }

    @Test
    void changingLimitCanChangeSortedSelectionButNeverProvidesContinuation() throws Exception {
        QueryGraphTool tool = branchingTool(false);
        Map<String, Object> full = tool.handle(Map.of("from", ROOT, "limit", 4));
        Map<String, Object> smaller = tool.handle(Map.of("from", ROOT, "limit", 3));
        assertThat(rows(full)).extracting(row -> row.get("artifactId"))
                .containsExactly("java.class:A", "java.class:B", "java.class:C", "java.class:Z");
        assertThat(rows(smaller)).extracting(row -> row.get("artifactId"))
                .containsExactly("java.class:A", "java.class:B", "java.class:Z");
        MaddSeamTestSupport seam = new MaddSeamTestSupport();
        seam.register("query_graph", 2048, tool::handle);
        JsonNode out = seam.call("query_graph", Map.of("from", ROOT, "limit", 4));
        assertThat(out.path("nodes").size()).isBetween(1, 3);
        assertThat(out.path("diagnostics").toString()).contains("does not provide continuation")
                .doesNotContain("same prefix");
    }

    @Test
    void aDifferentLimitCanExcludeAnIndivisibleFirstSortedRow() throws Exception {
        QueryGraphTool tool = branchingTool(true);
        Map<String, Object> full = tool.handle(Map.of("from", ROOT, "limit", 4));
        Map<String, Object> smaller = tool.handle(Map.of("from", ROOT, "limit", 1));
        assertThat(rows(full).get(0).get("artifactId")).isEqualTo("java.class:A");
        assertThat(rows(smaller)).extracting(row -> row.get("artifactId")).containsExactly("java.class:B");
        MaddSeamTestSupport seam = new MaddSeamTestSupport();
        seam.register("query_graph", 2048, tool::handle);
        JsonNode refused = seam.call("query_graph", Map.of("from", ROOT, "limit", 4));
        assertRefusal(refused, "first_row_too_large");
        assertThat(refused.path("diagnostics").toString()).contains("individual row")
                .doesNotContain("Lowering limit cannot help");
        JsonNode delivered = seam.call("query_graph", Map.of("from", ROOT, "limit", 1));
        assertThat(delivered.path("nodes").get(0).path("artifactId").asText()).isEqualTo("java.class:B");
    }

    private QueryGraphTool branchingTool(boolean reverseRootOrder) {
        Evidence evidence = new Evidence("query-fixture", "src/Root.java", 1, 2, "call", "fixture", Confidence.EXACT);
        List<Artifact> artifacts = new ArrayList<>();
        artifacts.add(artifact(ROOT, "Root", "src/Root.java:1", evidence));
        for (String name : List.of("A", "B", "C", "Z")) {
            int padding = reverseRootOrder ? (name.equals("A") ? 3000 : 0) : 900;
            artifacts.add(artifact("java.class:" + name, name, "src/" + name + "x".repeat(padding) + ".java:2", evidence));
        }
        List<Link> links = new ArrayList<>();
        links.add(link("e0", ROOT, "java.class:" + (reverseRootOrder ? "B" : "A"), evidence));
        links.add(link("e1", ROOT, "java.class:" + (reverseRootOrder ? "A" : "B"), evidence));
        links.add(link("e2", "java.class:A", "java.class:Z", evidence));
        links.add(link("e3", "java.class:B", "java.class:C", evidence));
        return persistedTool(artifacts, links);
    }

    private static Link link(String id, String from, String to, Evidence evidence) {
        return new Link(id, from, to, "manual.call", Confidence.EXACT, "fixture", Map.of(),
                "query-fixture", "generation-1", List.of(evidence));
    }

    @Test
    void notIndexedRetainsItsHonestStatusAndBytes() throws Exception {
        QueryGraphTool tool = new QueryGraphTool(new McpRetrievalFacade(new RetrievalService()));
        String original = ResponseJson.toJson(tool.handle(Map.of()));
        assertThat(over(tool).callText("query_graph", Map.of())).isEqualTo(original);
        assertThat(JSON.readTree(original).path("freshness").asText()).isEqualTo("NOT_INDEXED");
        assertThat(GraphQueryBoundedSchemaTest.matches(JSON.readTree(original))).isTrue();
    }

    private static Map<String, Object> args(String mode, boolean scoped, int limit) {
        Map<String, Object> args = new LinkedHashMap<>();
        if (mode.equals("nodes") || scoped) args.put("from", ROOT);
        if (mode.equals("buckets")) args.put("groupBy", "edge-type");
        args.put("maxDepth", 8);
        args.put("limit", limit);
        return args;
    }

    private static MaddSeamTestSupport over(QueryGraphTool tool) {
        MaddSeamTestSupport seam = new MaddSeamTestSupport();
        seam.gateway.register(tool.descriptor(), tool::handle);
        return seam;
    }

    private QueryGraphTool tool(int count, int padding) {
        List<Artifact> artifacts = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        Evidence evidence = new Evidence("query-fixture", "src/Root.java", 1, 2, "call", "fixture", Confidence.EXACT);
        artifacts.add(artifact(ROOT, "Root", "src/Root.java:1", evidence));
        for (int i = 0; i < count; i++) {
            String id = id(i, padding);
            artifacts.add(artifact(id, "N" + i, "src/N" + i + ".java:2", evidence));
            links.add(new Link("edge:" + i, ROOT, id, type(i, padding), Confidence.EXACT, "fixture",
                    Map.of(), "query-fixture", "generation-1", List.of(evidence)));
        }
        return persistedTool(artifacts, links);
    }

    private QueryGraphTool persistedTool(List<Artifact> artifacts, List<Link> links) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        indexes.add(lucene);
        lucene.index(artifacts, "generation-1");
        GraphSnapshotStore store = new GraphSnapshotStore();
        store.save(IndexingCoordinator.graphSnapshotPath(root), store.build("generation-1", "generation-1", artifacts, links));
        IndexingManifestStore manifests = new IndexingManifestStore();
        manifests.save(IndexingCoordinator.manifestPath(root), new IndexingManifest("generation-1",
                artifacts.size(), Map.of(), List.of(), List.of(), "2026-11-10T00:00:00Z"));
        RetrievalService service = new RetrievalService(null, lucene, new GraphTraversalService(), store, manifests, root)
                .withEdgeTypeRegistry(EdgeTypeRegistry.build(List.of(), null)).withDeclaredArtifactKinds(Set.of("java.class"));
        return new QueryGraphTool(new McpRetrievalFacade(service));
    }

    private static Artifact artifact(String id, String name, String location, Evidence evidence) {
        return new Artifact(id, "java.class", "root", name, id, "node", "node", location,
                Map.of(), "query-fixture", "generation-1", List.of(evidence));
    }

    private static String id(int i, int padding) { return "java.class:N%03d".formatted(i) + "界".repeat(padding); }
    private static String type(int i, int padding) { return "manual.t%03d_".formatted(i) + "x".repeat(padding * 3); }
}
