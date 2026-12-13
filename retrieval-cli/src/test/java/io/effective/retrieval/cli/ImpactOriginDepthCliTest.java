package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 512 (T007, FR-001/FR-003/FR-009): {@code er impact} on every format. JSON carries {@code originLocation}
 * right after {@code originArtifactId} when the subject resolves and none otherwise, plus the depth-limit
 * diagnostic when {@code --max-depth} cuts the walk; text and Markdown print the location line. Synthetic
 * {@code com.acme} chain: Router -> Controller -> Service.
 */
class ImpactOriginDepthCliTest {

    private static final String SERVICE = "java.class:com.acme.inventory.InventoryService";
    private static final String CONTROLLER = "java.class:com.acme.inventory.InventoryController";
    private static final String ROUTER = "java.class:com.acme.inventory.InventoryRouter";
    private static final String SERVICE_FILE = "src/main/java/com/acme/inventory/InventoryService.java";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    Path projectRoot;

    @Test
    void jsonNamesTheLocationRightAfterTheIdAndDisclosesTheDepthLimit() throws Exception {
        RetrievalCliFacade cli = new RetrievalCliFacade(indexed());

        JsonNode page = json(CliTestFixture.run(cli, "impact", SERVICE, "--max-depth", "1", "--format", "json"));

        List<String> keys = new ArrayList<>();
        page.fieldNames().forEachRemaining(keys::add);
        assertThat(keys.subList(0, 2)).containsExactly("originArtifactId", "originLocation");
        assertThat(page.path("originLocation").path("path").asText()).isEqualTo(SERVICE_FILE);
        assertThat(page.path("originLocation").path("startLine").asInt()).isEqualTo(7);
        assertThat(page.path("originLocation").path("endLine").asInt()).isEqualTo(44);
        assertThat(page.path("diagnostics").toString()).contains("impact.depth_limit_reached");
        assertThat(json(CliTestFixture.run(cli, "impact", SERVICE, "--format", "json")).path("diagnostics")
                .toString()).doesNotContain("impact.depth_limit_reached");
    }

    @Test
    void jsonForAnUnresolvedSubjectHasNoLocation() throws Exception {
        RetrievalCliFacade cli = new RetrievalCliFacade(indexed());

        JsonNode page = json(CliTestFixture.run(cli, "impact", "java.class:com.acme.inventory.Missing",
                "--format", "json"));

        assertThat(page.has("originLocation")).isFalse();
    }

    @Test
    void textAndMarkdownPrintTheLocationLine() {
        RetrievalCliFacade cli = new RetrievalCliFacade(indexed());

        String markdown = CliTestFixture.run(cli, "impact", SERVICE, "--format", "markdown").stdout();
        String plain = CliTestFixture.run(cli, "impact", SERVICE, "--format", "plain").stdout();

        assertThat(markdown).contains("\n\norigin location: " + SERVICE_FILE + ":7-44\n\n");
        assertThat(plain).contains("origin location: " + SERVICE_FILE + ":7-44\n");
    }

    private static JsonNode json(CliTestFixture.Invocation inv) throws Exception {
        assertThat(inv.exitCode()).as(inv.stderr()).isZero();
        return MAPPER.readTree(inv.stdout());
    }

    private RetrievalService indexed() {
        List<Artifact> artifacts = List.of(artifact(SERVICE, "InventoryService", 7, 44),
                artifact(CONTROLLER, "InventoryController", 3, 30), artifact(ROUTER, "InventoryRouter", 2, 12));
        List<Link> links = List.of(link(CONTROLLER, SERVICE), link(ROUTER, CONTROLLER));
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(artifacts, "generation-1");
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build("generation-1", "generation-1", artifacts, links));
        IndexingManifestStore manifests = new IndexingManifestStore();
        manifests.save(IndexingCoordinator.manifestPath(projectRoot), new IndexingManifest("generation-1",
                artifacts.size(), Map.of(), List.of(), List.of(), "2026-11-27T00:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifests, projectRoot);
    }

    private static Artifact artifact(String id, String name, int start, int end) {
        String file = "src/main/java/com/acme/inventory/" + name + ".java";
        Evidence evidence = new Evidence("acme-fixture", file, start, end, name, "fixture", Confidence.EXACT);
        return new Artifact(id, "java.class", "inventory", name, id.substring(id.indexOf(':') + 1),
                "summary " + name, "search " + name, file + ":L" + start + "-L" + end, Map.of(), "acme-fixture",
                "generation-1", List.of(evidence));
    }

    private static Link link(String sourceId, String targetId) {
        Evidence evidence = new Evidence("acme-fixture", "src/link.java", 1, 1, "calls", "fixture",
                Confidence.EXACT);
        return new Link(sourceId + "|calls|" + targetId, sourceId, targetId, "calls", Confidence.EXACT, "fixture",
                Map.of(), "acme-fixture", "generation-1", List.of(evidence));
    }
}
