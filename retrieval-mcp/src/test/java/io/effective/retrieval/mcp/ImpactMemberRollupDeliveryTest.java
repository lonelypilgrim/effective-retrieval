package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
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
import io.effective.retrieval.mcp.tools.ImpactTool;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 411 (FR-017a): the roll-up and its {@code viaMember} attribution survive the served delivery
 * paths, through the real {@code callTool} seam: the cursor follow-up page and deferred (MADD) delivery
 * fetched back with {@code read_cached_result}.
 */
class ImpactMemberRollupDeliveryTest {
    private static final String T = "java.class:p.T";
    private static final String A = "java.method:p.T#a()";
    private static final String B = "java.method:p.T#b()";

    @TempDir
    Path projectRoot;

    @Test
    void theCursorFollowUpPageKeepsTheAttribution() throws Exception {
        MaddSeamTestSupport served = servedOver(indexed(12));

        JsonNode first = served.call("impact", Map.of("artifactId", T, "maxDepth", 1, "maxResults", 10));
        JsonNode second = served.call("impact", Map.of("artifactId", T, "maxDepth", 1, "maxResults", 10,
                "cursor", first.path("pageInfo").path("cursor").asText()));

        assertThat(attributions(first)).hasSize(10).allMatch(via -> via.equals(A));
        assertThat(ids(second)).containsExactly("java.method:q.C10#c()", "java.method:q.C11#c()",
                "java.method:q.Z#z()");
        assertThat(attributions(second)).containsExactly(A, A, B);
    }

    @Test
    void aDeferredRolledUpAnswerIsFetchedBackWithItsAttribution() throws Exception {
        MaddSeamTestSupport served = servedOver(indexed(3));
        String direct = served.callText("impact", Map.of("artifactId", T, "maxDepth", 1));

        JsonNode envelope = served.call("impact", Map.of("artifactId", T, "maxDepth", 1, "deliveryPolicy", "defer"));
        String fetched = served.callText("read_cached_result",
                Map.of("resultHandle", envelope.path("resultHandle").asText()));

        assertThat(envelope.path("status").asText()).isEqualTo("deferred");
        assertThat(fetched).isEqualTo(direct);
        JsonNode payload = McpEntrypointFixture.JSON.readTree(fetched);
        assertThat(attributions(payload)).containsExactly(A, A, A, B);
        assertThat(payload.path("diagnostics").path(0).path("code").asText()).isEqualTo("impact.member_rollup");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aServedRolledUpHonestZeroIsEmptyOpenAndSaysWhatItCovered() throws Exception {
        // FR-011 through the real gateway, plugin registry and an indexed Java project: completeness and
        // posture are built at the MCP layer from the registry, so a service-level test cannot see them.
        Map<String, Object> page = (Map<String, Object>) SchemaConformanceFixture.shared()
                .invoke("impact", Map.of("artifactId", "java.class:example.GreeterTest"));
        JsonNode payload = McpEntrypointFixture.JSON.valueToTree(page);

        assertThat(payload.path("completeness").path("state").asText()).isEqualTo("empty");
        assertThat(payload.path("completeness").path("posture").asText()).isEqualTo("open");
        List<String> codes = new ArrayList<>();
        payload.path("diagnostics").forEach(d -> codes.add(d.path("code").asText()));
        assertThat(codes).containsExactly("impact.member_rollup", "impact.no_dependents");
        JsonNode zero = payload.path("diagnostics").path(1);
        assertThat(zero.path("message").asText()).isEqualTo("java.class:example.GreeterTest and its 1 declared "
                + "member have no recorded dependents. A reference to the type that no link records (unresolved, "
                + "ambiguous, external, or an index built with type-reference links off) is not counted.");
        assertThat(zero.path("recommendedAction").asText())
                .isEqualTo("Use search_source to find references to the type that no link records.");
    }

    /** Row attribution, reading a hoisted {@code impactedDefaults.viaMember} when every row shares it. */
    private static List<String> attributions(JsonNode payload) {
        JsonNode defaults = payload.path("impactedDefaults");
        List<String> out = new ArrayList<>();
        payload.path("impacted").forEach(row -> out.add(row.has("viaMember") ? row.path("viaMember").asText()
                : defaults.path("viaMember").asText("-")));
        return out;
    }

    private static List<String> ids(JsonNode payload) {
        List<String> out = new ArrayList<>();
        payload.path("impacted").forEach(row -> out.add(row.path("id").asText()));
        return out;
    }

    private static MaddSeamTestSupport servedOver(RetrievalService service) {
        MaddSeamTestSupport served = new MaddSeamTestSupport();
        ImpactTool tool = new ImpactTool(new McpRetrievalFacade(service));
        served.register("impact", 65_536, in -> ImpactTool.toPayload(tool.handle(in), null));
        return served;
    }

    /** T declares a and b; {@code callers} methods call a, and one more calls b. */
    private RetrievalService indexed(int callers) {
        List<Artifact> artifacts = new ArrayList<>(List.of(artifact(T, "java.class", "T"), artifact(A, "java.method", "a"),
                artifact(B, "java.method", "b"), artifact("java.method:q.Z#z()", "java.method", "z")));
        List<Link> links = new ArrayList<>(List.of(link(T, A, "declares"), link(T, B, "declares"),
                link("java.method:q.Z#z()", B, "calls")));
        for (int i = 0; i < callers; i++) {
            String caller = "java.method:q.C%02d#c()".formatted(i);
            artifacts.add(artifact(caller, "java.method", "c"));
            links.add(link(caller, A, "calls"));
        }
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, "generation-1");
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build("generation-1", "generation-1", artifacts, links));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot), new IndexingManifest("generation-1",
                artifacts.size(), Map.of(), List.of(), List.of(), "2026-11-09T00:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore,
                projectRoot);
    }

    private static Artifact artifact(String id, String kind, String name) {
        String file = "src/" + id.substring(id.indexOf(':') + 1).split("#")[0].replace('.', '/') + ".java";
        Evidence evidence = new Evidence("rollup-fixture", file, 1, 9, name, "fixture", Confidence.EXACT);
        return new Artifact(id, kind, "p", name, id.substring(id.indexOf(':') + 1), "summary " + name,
                "search " + name, file + ":L1-L9", Map.of(), "rollup-fixture", "generation-1", List.of(evidence));
    }

    private static Link link(String sourceId, String targetId, String type) {
        Evidence evidence = new Evidence("rollup-fixture", "src/link.java", 1, 1, type, "fixture", Confidence.EXACT);
        return new Link(sourceId + "|" + type + "|" + targetId, sourceId, targetId, type, Confidence.EXACT,
                "fixture", Map.of(), "rollup-fixture", "generation-1", List.of(evidence));
    }
}
