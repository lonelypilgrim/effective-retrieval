import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Feature 389: the page-size fixture. {@value #LEXICAL_MATCHES} {@code java.class} artifacts whose name
 * and body all match {@link #QUERY}, so any page size up to 100 is filled by lexical rows, plus
 * {@value #CALLERS} callers linked by {@code calls} to the first five widgets and matching nothing
 * lexically — those are what the graph appendix (default {@code graphExpand} + {@code subjectSeed})
 * adds as {@code MatchPhase.GRAPH} rows, so a served page carries BOTH row classes and the
 * non-appendix cap can be proven to count only the non-appendix rows (spec FR-002, contract C2).
 *
 * <p>Rows are small (no explanation, one evidence) so a 40-row page plus its appendix stays far
 * under the 32,768-byte default {@code maxResponseSize}: 387's truncation cannot fire on the
 * served-page pin, and the pin therefore never has to choose between the cap and the bound.
 */
public final class PageDefaultFixture {

    private PageDefaultFixture() {
    }

    /** Pinned so captured payloads carry a stable {@code generationId}. */
    public static final String GENERATION = "generation-389-fixture";

    public static final String QUERY = "PagedWidget";

    /** More than the largest candidate page (40) plus a full 20-row first page (T007 needs > 20 + 40). */
    public static final int LEXICAL_MATCHES = 140;

    public static final int CALLERS = 6;

    public static RetrievalService fixtureService(Path projectRoot) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        List<Artifact> artifacts = artifacts();
        List<Link> links = links();
        lucene.index(artifacts, GENERATION);
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build(GENERATION, GENERATION, artifacts, links));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest(GENERATION, artifacts.size(), Map.of(), List.of(), List.of(),
                        "2026-09-06T00:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore,
                projectRoot);
    }

    public static List<Artifact> artifacts() {
        List<Artifact> artifacts = new ArrayList<>();
        for (int i = 1; i <= LEXICAL_MATCHES; i++) {
            String name = String.format("PagedWidget%03d", i);
            artifacts.add(artifact("java.class:com.example.paged." + name, name,
                    "PagedWidget paged widget body " + i));
        }
        for (int i = 1; i <= CALLERS; i++) {
            String name = "Caller" + i;
            artifacts.add(artifact("java.class:com.example.paged." + name, name,
                    "unrelated caller body " + i));
        }
        return artifacts;
    }

    public static List<Link> links() {
        List<Link> links = new ArrayList<>();
        for (int i = 1; i <= CALLERS; i++) {
            for (int w = 1; w <= 5; w++) {
                String target = String.format("java.class:com.example.paged.PagedWidget%03d", w);
                links.add(link("java.class:com.example.paged.Caller" + i, target));
            }
        }
        return links;
    }

    private static Artifact artifact(String id, String name, String text) {
        String qualified = id.substring(id.indexOf(':') + 1);
        String path = "src/main/java/" + qualified.replace('.', '/') + ".java";
        Evidence evidence = new Evidence("fixture", path, 1, 20, name, "fixture", Confidence.EXACT);
        return new Artifact(id, "java.class", "paged", name, qualified, "summary of " + name, text, path,
                Map.of(), "fixture", GENERATION, List.of(evidence));
    }

    private static Link link(String source, String target) {
        return new Link(source + "|calls|" + target, source, target, "calls", Confidence.EXACT,
                "fixture", Map.of(), "fixture", GENERATION,
                List.of(new Evidence("fixture", "src/main/java/Graph.java", 1, 1, source, "fixture",
                        Confidence.EXACT)));
    }
}
