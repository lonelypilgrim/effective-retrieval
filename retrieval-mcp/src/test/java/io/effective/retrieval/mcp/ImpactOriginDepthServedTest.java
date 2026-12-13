package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.SourceLocationDeriver;
import io.effective.retrieval.core.api.output.ArtifactRefFactory;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.golden.SchemaValidator;
import io.effective.retrieval.mcp.schema.ServedSchemas;
import io.effective.retrieval.mcp.tools.ImpactTool;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 512 (T006/T013, FR-001/FR-002/FR-003/FR-005/FR-006): the served {@code impact} reply through the real
 * serve loop. {@code originLocation} sits right after {@code originArtifactId} and equals what {@code get_artifact}
 * derives; it is absent when the subject does not resolve; a depth-cut reply carries the INFO diagnostic and a
 * relaxable {@code maxDepth} bound whose limit is the request's; and every one of these replies validates against
 * the served output schema. A deferred reply read back through {@code read_cached_result} keeps the key. The
 * fixture is the chain {@code InventoryController -> InventoryService -> InventoryDao} plus a caller of the
 * controller, all synthetic {@code com.acme}.
 */
class ImpactOriginDepthServedTest {

    private static final String DAO = "java.class:com.acme.inventory.InventoryDao";
    private static final String SERVICE = "java.class:com.acme.inventory.InventoryService";
    private static final String CONTROLLER = "java.class:com.acme.inventory.InventoryController";
    private static final String ROUTER = "java.class:com.acme.inventory.InventoryRouter";
    private static final int BOUND = 65_536;

    @TempDir
    Path projectRoot;

    private Artifact dao;
    private MaddSeamTestSupport served;

    @BeforeEach
    void index() {
        dao = artifact(DAO, "InventoryDao", 4, 30);
        List<Artifact> artifacts = List.of(dao, artifact(SERVICE, "InventoryService", 6, 52),
                artifact(CONTROLLER, "InventoryController", 3, 41), artifact(ROUTER, "InventoryRouter", 2, 18));
        List<Link> links = List.of(link(SERVICE, DAO), link(CONTROLLER, SERVICE), link(ROUTER, CONTROLLER));
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(artifacts, "generation-1");
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build("generation-1", "generation-1", artifacts, links));
        IndexingManifestStore manifests = new IndexingManifestStore();
        manifests.save(IndexingCoordinator.manifestPath(projectRoot), new IndexingManifest("generation-1",
                artifacts.size(), Map.of(), List.of(), List.of(), "2026-11-27T00:00:00Z"));
        RetrievalService service = new RetrievalService(null, lucene, new GraphTraversalService(), graphStore,
                manifests, projectRoot);
        ImpactTool tool = new ImpactTool(new McpRetrievalFacade(service));
        served = new MaddSeamTestSupport();
        served.register("impact", BOUND, in -> ImpactTool.toPayload(tool.handle(in), null));
    }

    @Test
    void aResolvedReplyNamesTheSubjectsLocationRightAfterItsId() throws Exception {
        JsonNode reply = impact(Map.of("artifactId", DAO));

        List<String> keys = new ArrayList<>();
        reply.fieldNames().forEachRemaining(keys::add);
        assertThat(keys.subList(0, 2)).containsExactly("originArtifactId", "originLocation");
        assertThat(McpEntrypointFixture.JSON.convertValue(reply.path("originLocation"), Map.class))
                .as("the same derivation get_artifact serves")
                .isEqualTo(ArtifactRefFactory.location(SourceLocationDeriver.served(dao)))
                .isEqualTo(Map.of("path", "src/main/java/com/acme/inventory/InventoryDao.java", "startLine", 4,
                        "endLine", 30, "rangePrecision", "ARTIFACT_RANGE", "coordinateSource", "PRIMARY_EVIDENCE"));
        assertThat(violations(reply)).isEmpty();
    }

    @Test
    void anUnresolvedReplyHasNoLocationAndStillValidates() throws Exception {
        JsonNode reply = impact(Map.of("artifactId", "java.class:com.acme.inventory.Missing"));

        assertThat(reply.has("originLocation")).isFalse();
        assertThat(reply.path("diagnostics").toString()).contains("impact.artifact_not_found");
        assertThat(violations(reply)).isEmpty();
    }

    @Test
    void aDepthCutReplyDisclosesTheLimitAndNamesMaxDepthAsRelaxable() throws Exception {
        JsonNode reply = impact(Map.of("artifactId", DAO, "maxDepth", 2));

        JsonNode limit = diagnostic(reply, "impact.depth_limit_reached");
        assertThat(limit).as("the controller at depth 2 still has the router depending on it").isNotNull();
        assertThat(limit.path("severity").asText()).isEqualTo("INFO");
        assertThat(limit.path("details").path("maxDepth").asInt()).isEqualTo(2);
        assertThat(limit.path("details").path("frontierNodes").asInt()).isEqualTo(1);
        assertThat(limit.path("message").asText())
                .isEqualTo("Impact walk stopped at maxDepth 2: 1 artifact(s) at that depth have dependents not walked");
        assertThat(limit.path("recommendedAction").asText())
                .isEqualTo("Raise maxDepth above 2 to see the dependents beyond that depth");
        JsonNode bounds = reply.path("completeness").path("bounds");
        assertThat(bounds.size()).isEqualTo(1);
        assertThat(bounds.path(0).path("name").asText()).isEqualTo("maxDepth");
        assertThat(bounds.path(0).path("limit").asInt()).isEqualTo(2);
        assertThat(bounds.path(0).path("relaxable").asBoolean()).isTrue();
        assertThat(reply.path("completeness").path("state").asText()).isEqualTo("truncated");
        assertThat(violations(reply)).isEmpty();
    }

    @Test
    void aReplyThatReachedTheEndOfTheGraphDisclosesNothing() throws Exception {
        for (int depth : List.of(3, 8)) {
            JsonNode reply = impact(Map.of("artifactId", DAO, "maxDepth", depth));

            assertThat(diagnostic(reply, "impact.depth_limit_reached")).as("maxDepth %d", depth).isNull();
            assertThat(reply.has("completeness")).as("maxDepth %d", depth).isFalse();
            assertThat(reply.path("impacted").size()).isEqualTo(3);
        }
    }

    @Test
    void theDepthLimitAndTheResultCapAreReportedTogetherInOrder() throws Exception {
        JsonNode reply = impact(Map.of("artifactId", DAO, "maxDepth", 2, "maxResults", 1));

        JsonNode bounds = reply.path("completeness").path("bounds");
        assertThat(bounds.size()).isEqualTo(2);
        assertThat(bounds.path(0).path("name").asText()).isEqualTo("maxResults");
        assertThat(bounds.path(1).path("name").asText()).isEqualTo("maxDepth");
        assertThat(diagnostic(reply, "impact.depth_limit_reached")).as("emitted on every page").isNotNull();
        JsonNode next = impact(Map.of("artifactId", DAO, "maxDepth", 2, "maxResults", 1,
                "cursor", reply.path("pageInfo").path("cursor").asText()));
        assertThat(diagnostic(next, "impact.depth_limit_reached")).as("and on the next page").isNotNull();
        assertThat(reply.path("originLocation").isObject()).as("the first page carries a location").isTrue();
        assertThat(next.path("originLocation")).isEqualTo(reply.path("originLocation"));
    }

    @Test
    void aDeferredReplyKeepsItsLocationThroughTheCache() throws Exception {
        JsonNode direct = impact(Map.of("artifactId", DAO, "maxDepth", 2));
        JsonNode envelope = served.call("impact", Map.of("artifactId", DAO, "maxDepth", 2, "deliveryPolicy", "defer"));
        assertThat(envelope.path("status").asText()).isEqualTo("deferred");
        String handle = envelope.path("resultHandle").asText();

        JsonNode whole = served.call("read_cached_result", Map.of("resultHandle", handle));
        JsonNode summary = served.call("read_cached_result", Map.of("resultHandle", handle, "delivery", "summary"));
        JsonNode sliced = served.call("read_cached_result",
                Map.of("resultHandle", handle, "include", List.of("originLocation")));

        assertThat(direct.path("originLocation").isObject()).as("the direct reply carries a location").isTrue();
        assertThat(whole.path("originLocation")).isEqualTo(direct.path("originLocation"));
        assertThat(summary.path("originLocation")).isEqualTo(direct.path("originLocation"));
        assertThat(sliced.path("originLocation")).isEqualTo(direct.path("originLocation"));
        assertThat(sliced.has("impacted")).as("the slice is the requested section").isFalse();
    }

    private JsonNode impact(Map<String, Object> args) throws Exception {
        Map<String, Object> request = new HashMap<>(args);
        request.putIfAbsent("deliveryPolicy", "direct");
        return served.call("impact", request);
    }

    /**
     * Schema violations of a served reply, after restoring the KDefaults rows the wire compaction hoisted. The reply
     * is otherwise validated as sent: feature 518 took {@code diagnostics} out of impact branch 0's {@code required}
     * (ResponseJson Rule 1 strips an empty list), so a clean reply needs no restoration.
     */
    private static List<String> violations(JsonNode reply) {
        JsonNode restored = OutputClosureReplyTest.restore(reply);
        return SchemaValidator.validate(ServedSchemas.served().outputSchema("impact"), restored).stream()
                .map(SchemaValidator.Violation::toString).toList();
    }

    private static JsonNode diagnostic(JsonNode reply, String code) {
        for (JsonNode d : reply.path("diagnostics")) {
            if (code.equals(d.path("code").asText())) {
                return d;
            }
        }
        return null;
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
