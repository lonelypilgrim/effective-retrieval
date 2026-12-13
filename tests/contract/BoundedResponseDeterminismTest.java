package contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.source.SourceContentSearchService;
import io.effective.retrieval.core.runtime.source.SourceSearchRequest;
import io.effective.retrieval.core.runtime.source.SourceSearchResult;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 083 (T020 / SC-002, SC-004, determinism): repeated identical requests return identical pageInfo
 * (same counts AND same deterministic byte/token estimates) and stable order across the v1 tools; and the
 * concise search estimate is strictly smaller than full.
 */
class BoundedResponseDeterminismTest {
    @TempDir
    Path projectRoot;

    @Test
    void searchPageInfoAndOrderAreByteIdenticalAcrossRepeatedCalls() {
        RetrievalService service = searchService(25);
        RetrievalControls controls = new RetrievalControls(0.0, 20, 1_000_000, 8, 8, 200, true, Set.of(), Set.of());

        AgentNavigationResponse<RankedResult> a = service.searchArtifactsForAgent("Order", null, null, controls);
        AgentNavigationResponse<RankedResult> b = service.searchArtifactsForAgent("Order", null, null, controls);

        assertThat(b.pageInfo()).isEqualTo(a.pageInfo());
        assertThat(b.data()).extracting(RankedResult::artifactId)
                .containsExactlyElementsOf(a.data().stream().map(RankedResult::artifactId).toList());
    }

    @Test
    void conciseSearchTokenEstimateIsStrictlyLessThanFull() {
        RetrievalService service = searchService(10);
        AgentNavigationResponse<RankedResult> full = service.searchArtifactsForAgent("Order", null, null,
                new RetrievalControls(0.0, 20, 1_000_000, 8, 8, 200, true, Set.of(), Set.of(), DetailLevel.FULL));
        AgentNavigationResponse<RankedResult> concise = service.searchArtifactsForAgent("Order", null, null,
                new RetrievalControls(0.0, 20, 1_000_000, 8, 8, 200, true, Set.of(), Set.of(), DetailLevel.STANDARD));

        assertThat(concise.pageInfo().byteEstimate()).isLessThan(full.pageInfo().byteEstimate());
        assertThat(concise.pageInfo().tokenEstimate()).isLessThan(full.pageInfo().tokenEstimate());
    }

    @Test
    void impactPageInfoIsByteIdenticalAcrossRepeatedCalls() {
        RetrievalService service = impactService(7);
        RetrievalControls controls = new RetrievalControls(0.25, 3, 32768, 8, 8, 200, true, Set.of(), Set.of());

        ImpactResult a = service.impact(new ImpactQuery("db.table:orders", controls, null));
        ImpactResult b = service.impact(new ImpactQuery("db.table:orders", controls, null));

        assertThat(b.pageInfo()).isEqualTo(a.pageInfo());
        assertThat(b).isEqualTo(a);
    }

    @Test
    void sourceSearchPageInfoIsByteIdenticalAcrossRepeatedCalls() throws IOException {
        write("src/A.java", "class A { void widget() {} }");
        write("src/B.java", "class B { void widget() {} }");
        SourceContentSearchService service = new SourceContentSearchService();

        SourceSearchResult a = service.search(projectRoot, new SourceSearchRequest("widget"));
        SourceSearchResult b = service.search(projectRoot, new SourceSearchRequest("widget"));

        assertThat(b.pageInfo()).isEqualTo(a.pageInfo());
        assertThat(b.hits()).containsExactlyElementsOf(a.hits());
    }

    private RetrievalService searchService(int matching) {
        RetrievalService service = new RetrievalService();
        List<Artifact> artifacts = new ArrayList<>();
        for (int i = 0; i < matching; i++) {
            String id = String.format("java.class:Order%03d", i);
            String name = id.substring(id.indexOf(':') + 1);
            Evidence ev = new Evidence("det", "src/" + name + ".java", 1, 1, name, "f", Confidence.EXACT);
            artifacts.add(new Artifact(id, "java.class", "orders", name, name, "summary", name + " Order",
                    "src/" + name + ".java", Map.of(), "det", "artifacts-1", List.of(ev)));
        }
        service.addArtifacts(artifacts);
        return service;
    }

    private RetrievalService impactService(int dependents) {
        Artifact table = artifact("db.table:orders", "db.table", "ORDERS", "ORDERS", "db/schema.sql:L1-L4");
        List<Artifact> artifacts = new ArrayList<>(List.of(table));
        List<Link> links = new ArrayList<>();
        for (int i = 1; i <= dependents; i++) {
            String suffix = "%02d".formatted(i);
            Artifact d = artifact("java.class:Dependent" + suffix, "java.class", "Dependent" + suffix,
                    "com.example.Dependent" + suffix, "src/Dependent" + suffix + ".java:L1-L3");
            artifacts.add(d);
            links.add(link(d.id(), table.id(), "reads"));
        }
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

    private Artifact artifact(String id, String kind, String name, String qualifiedName, String sourceLocation) {
        Evidence ev = new Evidence("det", sourceLocation.substring(0, sourceLocation.indexOf(":L")),
                1, 1, name, "f", Confidence.EXACT);
        return new Artifact(id, kind, "orders", name, qualifiedName, "summary " + name,
                "search " + name + " " + qualifiedName, sourceLocation, Map.of(), "det",
                "fixture-generation", List.of(ev));
    }

    private Link link(String sourceId, String targetId, String type) {
        Evidence ev = new Evidence("det", "src/link.xml", 1, 1, type, "f", Confidence.EXACT);
        return new Link(sourceId + "|" + type + "|" + targetId, sourceId, targetId, type, Confidence.EXACT,
                "f", Map.of(), "det", "fixture-generation", List.of(ev));
    }

    private void write(String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
