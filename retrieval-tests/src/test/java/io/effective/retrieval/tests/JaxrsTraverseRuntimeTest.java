package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 350 (RC-003) — both new link types are walkable by the generic {@code traverse} surface
 * with no new tool and no new parameter.
 *
 * <p>The point being pinned is that a plugin's edges participate in ordinary graph traversal by
 * construction. ROADMAP #192 records the opposite failure mode elsewhere in this codebase:
 * {@code RelatedExpansionPolicy} resolves edge weights with {@code getOrDefault(edgeType, 0)}, so an
 * unregistered link type scores ZERO and is silently never followed — 920 `configured_as` edges
 * existed while the wiring walk reported {@code injects = 1}.
 */
class JaxrsTraverseRuntimeTest {

    private static final String GENERATION = "fixture-generation";
    private static final String ENDPOINT = "jaxrs.endpoint:com.acme.AccountResource#list()";
    private static final String HANDLER = "java.method:com.acme.AccountResource#list()";
    private static final String APPLICATION = "jaxrs.application:com.acme.RestApplication";

    @TempDir
    Path projectRoot;

    private RetrievalService service() {
        List<Artifact> artifacts = List.of(
                art(ENDPOINT, "jaxrs.endpoint", "/accounts",
                        Map.of("urlPatterns", List.of("/accounts"), "handlerType",
                                "com.acme.AccountResource", "handlerMethod", "list")),
                art(HANDLER, "java.method", "list", Map.of()),
                art(APPLICATION, "jaxrs.application", "/api",
                        Map.of("applicationPath", "/api", "applicationType", "com.acme.RestApplication")));
        List<Link> links = List.of(
                link(ENDPOINT, HANDLER, "jaxrs.endpoint.handled_by"),
                link(ENDPOINT, APPLICATION, "jaxrs.endpoint.mounted_under"));

        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(artifacts, GENERATION);
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build(GENERATION, GENERATION, artifacts, links));
        new IndexingManifestStore().save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest(GENERATION, artifacts.size(), Map.of(), List.of(), List.of(),
                        "2026-08-26T00:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore,
                new IndexingManifestStore(), projectRoot);
    }

    @Test
    @DisplayName("RC-003 — traverse reaches the handler over jaxrs.endpoint.handled_by")
    void traverseReachesTheHandlerOverTheBridge() {
        var result = service().traverse(new RetrievalService.TraverseQuery(ENDPOINT, HANDLER, 4, 5,
                Set.of("jaxrs.endpoint.handled_by"), RetrievalService.TraverseDirection.FORWARD));

        assertThat(result.paths()).isNotEmpty();
        assertThat(result.paths().getFirst().linkTypes())
                .containsExactly("jaxrs.endpoint.handled_by");
    }

    @Test
    @DisplayName("RC-003 — traverse reaches the application over jaxrs.endpoint.mounted_under")
    void traverseReachesTheApplicationOverTheMount() {
        var result = service().traverse(new RetrievalService.TraverseQuery(ENDPOINT, APPLICATION, 4, 5,
                Set.of("jaxrs.endpoint.mounted_under"), RetrievalService.TraverseDirection.FORWARD));

        assertThat(result.paths()).isNotEmpty();
        assertThat(result.paths().getFirst().linkTypes())
                .containsExactly("jaxrs.endpoint.mounted_under");
    }

    @Test
    @DisplayName("a linkTypeFilter naming the OTHER type finds no path — the filter is real")
    void aLinkTypeFilterNamingTheOtherTypeFindsNoPath() {
        // Without this, the two tests above would pass on an implementation that ignored the filter
        // entirely and walked every edge.
        var result = service().traverse(new RetrievalService.TraverseQuery(ENDPOINT, APPLICATION, 4, 5,
                Set.of("jaxrs.endpoint.handled_by"), RetrievalService.TraverseDirection.FORWARD));

        assertThat(result.paths()).isEmpty();
    }

    @Test
    @DisplayName("BOTH direction walks the bridge backwards, from handler to endpoint")
    void bothDirectionWalksTheBridgeBackwards() {
        var result = service().traverse(new RetrievalService.TraverseQuery(HANDLER, ENDPOINT, 4, 5,
                Set.of("jaxrs.endpoint.handled_by"), RetrievalService.TraverseDirection.BOTH));

        // BOTH is the direction ROADMAP #185's recovered chain relies on — reaching an endpoint from
        // its handler, against the edge. `isNotEmpty` alone would pass on a walk that found some
        // other path entirely, so the endpoints and the single hop are pinned exactly.
        assertThat(result.paths()).isNotEmpty();
        assertThat(result.paths().getFirst().artifactIds()).containsExactly(HANDLER, ENDPOINT);
        assertThat(result.paths().getFirst().linkTypes())
                .containsExactly("jaxrs.endpoint.handled_by");
    }

    @Test
    @DisplayName("FORWARD from the handler finds nothing — the reverse hop needs BOTH")
    void forwardFromTheHandlerFindsNothing() {
        var result = service().traverse(new RetrievalService.TraverseQuery(HANDLER, ENDPOINT, 4, 5,
                Set.of("jaxrs.endpoint.handled_by"), RetrievalService.TraverseDirection.FORWARD));

        // Without this, the BOTH test above would pass on an implementation that ignored direction.
        assertThat(result.paths()).isEmpty();
    }

    private static Artifact art(String id, String kind, String name, Map<String, Object> fields) {
        return new Artifact(id, kind, "root", name, id, "summary", "search " + name,
                "src/main/java/X.java:L1", fields, "fixture", GENERATION,
                List.of(new Evidence("fixture", "src/main/java/X.java", 1, 1, "", "fixture",
                        Confidence.EXACT)));
    }

    private static Link link(String sourceId, String targetId, String type) {
        return new Link(sourceId + "|" + type + "|" + targetId, sourceId, targetId, type,
                Confidence.EXACT, "fixture " + type, Map.of(), "jaxrs", GENERATION,
                List.of(new Evidence("jaxrs", "src/links.txt", 1, 1, "", "fixture", Confidence.EXACT)));
    }
}
