package contract;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.source.SourceContentSearchService;
import io.effective.retrieval.core.runtime.source.SourceHit;
import io.effective.retrieval.core.runtime.source.SourceSearchRequest;
import io.effective.retrieval.core.runtime.source.SourceSearchResult;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.io.IOException;
import java.lang.reflect.RecordComponent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 105 US2 (subordination invariant): source-content search is SEPARATE and subordinate. Running a
 * source scan has ZERO observable effect on the typed search_artifacts surface, and a source hit carries no
 * ranking score / confidence / artifact id — so lexical recall can never reorder or outrank typed/fact
 * results. {@code deterministic facts > lexical hits}.
 */
class SourceSearchSubordinationContractTest {
    @TempDir
    Path projectRoot;

    @Test
    void runningSourceSearchHasZeroEffectOnTypedSearchArtifacts() throws IOException {
        // A real source file so the scan has something to hit, plus a fixture-indexed typed artifact.
        Files.createDirectories(projectRoot.resolve("src"));
        Files.writeString(projectRoot.resolve("src/OrderController.java"),
                "class OrderController { /* OrderController lexical text */ }");

        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        IndexingCoordinator coordinator = new IndexingCoordinator(lucene, graphStore, manifestStore,
                List.of(typedPlugin()));
        RetrievalService service = new RetrievalService(coordinator, lucene, new GraphTraversalService(),
                graphStore, manifestStore, projectRoot);
        service.indexProject(projectRoot);

        RetrievalControls controls = new RetrievalControls(0.0, 10, 32768, 8, 8, 50, true, Set.of(), Set.of());
        List<RankedResult> before = service.searchArtifacts("OrderController", null, null, controls);

        // Run a source scan for the SAME query against the same project.
        SourceSearchResult scan = new SourceContentSearchService()
                .search(projectRoot, new SourceSearchRequest("OrderController"));
        assertThat(scan.hits()).isNotEmpty(); // the scan really ran and found lexical hits
        // Feature 397 (T013a): OrderController is a composed name, so this scan now carries the
        // front-door hint -- and it is exactly one advisory, on a call whose typed results below are
        // asserted to be byte-for-byte unaffected. The subordination invariant this test exists for
        // is what makes that pairing meaningful: the hint names the typed lane and changes nothing
        // about it.
        assertThat(scan.diagnostics()).hasSize(1);
        assertThat(scan.diagnostics().getFirst().code()).isEqualTo("source.identifier_shaped_query");

        List<RankedResult> after = service.searchArtifacts("OrderController", null, null, controls);

        // The typed surface is byte-for-byte unaffected by the scan.
        assertThat(after).extracting(RankedResult::artifactId)
                .containsExactlyElementsOf(before.stream().map(RankedResult::artifactId).toList());
        assertThat(after).extracting(RankedResult::rank)
                .containsExactlyElementsOf(before.stream().map(RankedResult::rank).toList());
        assertThat(after).extracting(RankedResult::confidence)
                .containsExactlyElementsOf(before.stream().map(RankedResult::confidence).toList());
        assertThat(before.getFirst().artifactId()).isEqualTo("java.class:com.example.OrderController");
    }

    @Test
    void repeatedSourceScansDoNotAccumulateStateOrAffectEachOther() throws IOException {
        Files.createDirectories(projectRoot.resolve("src"));
        Files.writeString(projectRoot.resolve("src/A.txt"), "needle one\nneedle two");
        SourceContentSearchService service = new SourceContentSearchService();

        SourceSearchResult first = service.search(projectRoot, new SourceSearchRequest("needle"));
        SourceSearchResult second = service.search(projectRoot, new SourceSearchRequest("needle"));
        SourceSearchResult third = service.search(projectRoot, new SourceSearchRequest("needle"));

        // The always-fresh scan is stateless: every run yields the same bounded result.
        assertThat(first.total()).isEqualTo(2);
        assertThat(second.followupHandles()).isEqualTo(first.followupHandles());
        assertThat(third.followupHandles()).isEqualTo(first.followupHandles());
        assertThat(third.hits()).isEqualTo(first.hits());
    }

    @Test
    void aSourceHitCarriesNoRankingScoreConfidenceOrArtifactId() {
        List<String> components = Arrays.stream(SourceHit.class.getRecordComponents())
                .map(RecordComponent::getName)
                .toList();
        assertThat(components).containsExactly("path", "line", "column", "snippet");
        assertThat(components).doesNotContain("score", "confidence", "rank", "artifactId", "id");
    }

    private RetrievalPlugin typedPlugin() {
        Artifact artifact = artifact("java.class:com.example.OrderController", "java.class", "OrderController",
                "com.example.OrderController");
        List<Artifact> artifacts = List.of(artifact);
        List<Link> links = List.of();
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor("subordination-fixture", "0.1.0", List.of(), List.of(), List.of(),
                        List.of(), List.of(), List.of(), List.of(), List.of());
            }

            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return List.of((root, context) -> artifacts);
            }

            @Override
            public List<LinkExtractor> linkExtractors() {
                return List.of(context -> links);
            }
        };
    }

    private Artifact artifact(String id, String kind, String name, String qualifiedName) {
        Evidence evidence = new Evidence("subordination-test", "src/" + name + ".java", 1, 2, name,
                "fixture", Confidence.EXACT);
        return new Artifact(id, kind, "orders", name, qualifiedName, "summary " + name,
                name + " controller", evidence.sourcePath() + ":L1-L2",
                Map.of(), "subordination-test", "fixture-generation", List.of(evidence));
    }
}
