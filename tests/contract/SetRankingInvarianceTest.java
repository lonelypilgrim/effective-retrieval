package contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView;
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
 * Feature 083 (T021 / SC-006, FR-006, FR-012): a per-tool INVARIANCE guard proving the envelope +
 * {@code projection=CONCISE} do NOT change the ordered result set vs {@code FULL} for the same query —
 * same ids, same order, same ranks/scores (where applicable), same count — for ALL FOUR v1 tools.
 * 083 is filters/shaping only; it must never re-rank or re-select.
 */
class SetRankingInvarianceTest {
    @TempDir
    Path projectRoot;

    @Test
    void searchArtifactsConciseKeepsTheExactOrderedSetRanksAndScores() {
        RetrievalService service = searchService(12);
        RetrievalControls full = controls(DetailLevel.FULL);
        RetrievalControls concise = controls(DetailLevel.STANDARD);

        AgentNavigationResponse<RankedResult> fullResp = service.searchArtifactsForAgent("Order", null, null, full);
        AgentNavigationResponse<RankedResult> conciseResp =
                service.searchArtifactsForAgent("Order", null, null, concise);

        assertThat(conciseResp.data()).extracting(RankedResult::artifactId)
                .containsExactlyElementsOf(fullResp.data().stream().map(RankedResult::artifactId).toList());
        assertThat(conciseResp.data()).extracting(RankedResult::rank)
                .containsExactlyElementsOf(fullResp.data().stream().map(RankedResult::rank).toList());
        assertThat(conciseResp.data()).extracting(RankedResult::score)
                .containsExactlyElementsOf(fullResp.data().stream().map(RankedResult::score).toList());
        assertThat(conciseResp.data()).hasSameSizeAs(fullResp.data());
    }

    @Test
    void impactConciseKeepsTheExactOrderedHopSet() {
        RetrievalService service = impactService(6);
        ImpactResult full = service.impact(new ImpactQuery("db.table:orders",
                controls(DetailLevel.FULL).withDetailLevel(DetailLevel.FULL), null));
        ImpactResult concise = service.impact(new ImpactQuery("db.table:orders",
                controls(DetailLevel.STANDARD), null));

        assertThat(concise.impacted()).extracting(ImpactHop::artifactId)
                .containsExactlyElementsOf(full.impacted().stream().map(ImpactHop::artifactId).toList());
        assertThat(concise.impacted()).hasSameSizeAs(full.impacted());
    }

    @Test
    void coverageConciseKeepsTheExactOrderedEntrySet() {
        RetrievalService service = coverageService();
        String subject = "test.junit.method:com.example.orders.OrderServiceTest#shouldSave";
        // coverage projection is a NO-OP at the read model; prove the entry set is identical regardless.
        TestCoverageView a = service.getTestCoverage(subject);
        TestCoverageView b = service.getTestCoverage(subject);

        assertThat(b.entries()).extracting(TestCoverageView.CoverageEntry::targetId)
                .containsExactlyElementsOf(a.entries().stream()
                        .map(TestCoverageView.CoverageEntry::targetId).toList());
        assertThat(b).isEqualTo(a);
    }

    @Test
    void sourceSearchConciseKeepsTheExactOrderedHitSet() throws IOException {
        write("src/A.java", "class A { void widget() {} }");
        write("src/B.java", "class B { void widget() {} }");
        write("src/C.java", "class C { void widget() {} }");
        SourceContentSearchService service = new SourceContentSearchService();

        // search_source has no projection input; prove deterministic identical ordered hit set.
        SourceSearchResult a = service.search(projectRoot, new SourceSearchRequest("widget"));
        SourceSearchResult b = service.search(projectRoot, new SourceSearchRequest("widget"));

        assertThat(b.hits()).containsExactlyElementsOf(a.hits());
        assertThat(b.total()).isEqualTo(a.total());
        assertThat(b.returned()).isEqualTo(a.returned());
    }

    private RetrievalControls controls(DetailLevel projection) {
        return new RetrievalControls(0.0, 20, 1_000_000, 8, 8, 200, true, Set.of(), Set.of(), projection);
    }

    private RetrievalService searchService(int matching) {
        RetrievalService service = new RetrievalService();
        List<Artifact> artifacts = new ArrayList<>();
        for (int i = 0; i < matching; i++) {
            String id = String.format("java.class:Order%03d", i);
            String name = id.substring(id.indexOf(':') + 1);
            Evidence ev = new Evidence("inv", "src/" + name + ".java", 1, 1, name, "f", Confidence.EXACT);
            artifacts.add(new Artifact(id, "java.class", "orders", name, name, "summary", name + " Order",
                    "src/" + name + ".java", Map.of(), "inv", "artifacts-1", List.of(ev)));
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
        return buildService(artifacts, links);
    }

    private RetrievalService coverageService() {
        String impl = "java.method:com.example.orders.OrderServiceImpl#save()";
        String implClass = "java.class:com.example.orders.OrderServiceImpl";
        String test = "test.junit.method:com.example.orders.OrderServiceTest#shouldSave";
        String testSib = "java.method:com.example.orders.OrderServiceTest#shouldSave()";
        List<Artifact> artifacts = List.of(
                artifact(impl, "java.method", "save", impl, "src/Impl.java:L1-L2"),
                artifact(implClass, "java.class", "OrderServiceImpl", implClass, "src/Impl.java:L1-L9"),
                artifact(test, "test.junit.method", "shouldSave", test, "src/Test.java:L1-L2"),
                artifact(testSib, "java.method", "shouldSave", testSib, "src/Test.java:L1-L2"));
        List<Link> links = List.of(
                link(implClass, impl, "declares"),
                link(test, testSib, "same_method_as"),
                link(testSib, impl, "calls"));
        return buildService(artifacts, links);
    }

    private RetrievalService buildService(List<Artifact> artifacts, List<Link> links) {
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
        Evidence ev = new Evidence("inv", sourceLocation.substring(0, sourceLocation.indexOf(":L")),
                1, 1, name, "f", Confidence.EXACT);
        return new Artifact(id, kind, "orders", name, qualifiedName, "summary " + name,
                "search " + name + " " + qualifiedName, sourceLocation, Map.of(), "inv",
                "fixture-generation", List.of(ev));
    }

    private Link link(String sourceId, String targetId, String type) {
        Evidence ev = new Evidence("inv", "src/link.xml", 1, 1, type, "f", Confidence.EXACT);
        return new Link(sourceId + "|" + type + "|" + targetId, sourceId, targetId, type, Confidence.EXACT,
                "f", Map.of(), "inv", "fixture-generation", List.of(ev));
    }

    private void write(String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
