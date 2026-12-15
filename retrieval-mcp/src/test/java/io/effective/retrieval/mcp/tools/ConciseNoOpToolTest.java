package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.source.SourceContentSearchService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 083/179 (T015, T017a / FR-005, FR-038): STANDARD (the single default) is a documented NO-OP
 * for get_test_coverage and search_source — every field is load-bearing, so {@code detailLevel=standard}
 * yields byte-for-byte identical payloads to {@code full} while still carrying the pageInfo envelope.
 * Known levels (summary/standard/full) are NOT rejected; an UNKNOWN detailLevel value IS rejected (FR-038).
 */
class ConciseNoOpToolTest {
    @TempDir
    Path projectRoot;

    @Test
    void coverageConciseEqualsFullByteForByteAndCarriesPageInfo() {
        GetTestCoverageTool tool = new GetTestCoverageTool(new McpRetrievalFacade(coverageService()));
        String subject = "test.junit.method:com.example.orders.OrderServiceTest#shouldSave";

        Map<String, Object> full = tool.handle(Map.of("artifactId", subject, "detailLevel", "full"));
        Map<String, Object> standard = tool.handle(Map.of("artifactId", subject, "detailLevel", "standard"));

        assertThat(standard).isEqualTo(full);
        assertThat(standard.get("status")).isEqualTo("ok");
        assertThat(standard.get("pageInfo")).isNotNull();
    }

    @Test
    void coverageRejectsUnknownDetailLevel() {
        GetTestCoverageTool tool = new GetTestCoverageTool(new McpRetrievalFacade(coverageService()));
        assertThatThrownBy(() -> tool.handle(Map.of("artifactId", "x", "detailLevel", "brief")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("detailLevel");
    }

    @Test
    void sourceConciseEqualsFullByteForByteAndCarriesPageInfo() throws IOException {
        write("src/A.java", "class A { void widget() {} }");
        SearchSourceTool tool = new SearchSourceTool(new SourceContentSearchService());

        Map<String, Object> full = tool.handle(Map.of(
                "query", "widget", "projectRoot", projectRoot.toString(), "detailLevel", "full"));
        Map<String, Object> standard = tool.handle(Map.of(
                "query", "widget", "projectRoot", projectRoot.toString(), "detailLevel", "standard"));

        assertThat(standard).isEqualTo(full);
        assertThat(standard.get("pageInfo")).isNotNull();
    }

    @Test
    void sourceAcceptsSummaryAndRejectsUnknownDetailLevel() throws IOException {
        write("src/A.java", "class A {}");
        SearchSourceTool tool = new SearchSourceTool(new SourceContentSearchService());
        // Feature 179: 'summary' is now a VALID detailLevel (was rejected as a projection value) — no-op for search_source.
        Map<String, Object> summary = tool.handle(Map.of(
                "query", "widget", "projectRoot", projectRoot.toString(), "detailLevel", "summary"));
        assertThat(summary.get("pageInfo")).isNotNull();
        assertThatThrownBy(() -> tool.handle(Map.of(
                "query", "x", "projectRoot", projectRoot.toString(), "detailLevel", "brief")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("detailLevel");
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
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, "generation-1");
        lucene.save(IndexingCoordinator.workspacePath(projectRoot));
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
