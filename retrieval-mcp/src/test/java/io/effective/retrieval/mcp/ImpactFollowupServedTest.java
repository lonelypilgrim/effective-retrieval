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
 * Feature 412 through the real {@code callTool} seam: the served continuation names a runnable
 * follow-up and only real narrowing controls (FR-002, FR-008); feature 415 keeps rows and corrects
 * the cursor over the descriptor bound; and a served text honest zero shows its remedy (FR-007).
 */
class ImpactFollowupServedTest {
    private static final String ORIGIN = "java.method:p.Target#run()";
    private static final int BOUND = 65_536;
    /** read_cached_result's own descriptor bound, enforced again after the handler's override. */
    private static final int READER_BOUND = 262_144;

    @TempDir
    Path projectRoot;

    @Test
    void belowTheBoundTheServedPageCarriesItsCursorAndARunnableFollowup() throws Exception {
        MaddSeamTestSupport served = servedOver(indexed(12, ""));

        JsonNode page = served.call("impact", Map.of("artifactId", ORIGIN, "maxResults", 5,
                "deliveryPolicy", "direct"));

        assertThat(page.has("truncation")).isFalse();
        String cursor = page.path("pageInfo").path("cursor").asText();
        assertThat(cursor).isNotBlank();
        assertThat(page.path("continuation").path("followupQuery").asText())
                .isEqualTo("impact '" + ORIGIN + "' --max-results 5 --cursor " + cursor);
        List<String> hints = new ArrayList<>();
        page.path("continuation").path("narrowingHints").forEach(h -> hints.add(h.asText()));
        assertThat(hints).containsExactly("lower max_depth", "raise max_results");
    }

    @Test
    void overTheBoundTheGatewayKeepsRowsAndAResumableCursor() throws Exception {
        String padding = "x".repeat(400);
        MaddSeamTestSupport served = servedOver(indexed(400, padding));

        String raw = served.callText("impact", Map.of("artifactId", ORIGIN, "maxResults", 400,
                "maxResponseSize", 1_000_000, "deliveryPolicy", "direct"));
        JsonNode page = McpEntrypointFixture.JSON.readTree(raw);

        assertThat(raw.getBytes(java.nio.charset.StandardCharsets.UTF_8).length).isLessThanOrEqualTo(BOUND);
        assertThat(page.path("truncation").isObject()).isTrue();
        assertThat(page.path("truncation").path("reason").asText()).isNotBlank();
        int kept = page.path("impacted").size();
        assertThat(kept).isBetween(1, 399);
        ImpactRowCarrierTest.assertPosition(page, 400, 0, kept);
    }

    @Test
    void underAutoAPageBetweenTheDeferralAndHardBoundsIsDeferredAndFetchedBackWhole() throws Exception {
        // FR-001's parity is a direct-delivery claim. Under the default `auto` policy a payload over 32,768
        // bytes is deferred, and the cached payload is the direct one, follow-up included.
        MaddSeamTestSupport served = servedOver(indexed(101, "y".repeat(330)));
        Map<String, Object> args = Map.of("artifactId", ORIGIN, "maxResults", 100, "maxResponseSize", 1_000_000);

        String direct = served.callText("impact", withPolicy(args, "direct"));
        JsonNode envelope = served.call("impact", withPolicy(args, "auto"));
        String fetched = served.callText("read_cached_result",
                Map.of("resultHandle", envelope.path("resultHandle").asText()));

        int directBytes = direct.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
        assertThat(directBytes).isBetween(32_769, BOUND);
        assertThat(McpEntrypointFixture.JSON.readTree(direct).has("truncation")).isFalse();
        assertThat(envelope.path("status").asText()).isEqualTo("deferred");
        assertThat(fetched).isEqualTo(direct);
        assertThat(McpEntrypointFixture.JSON.readTree(fetched).path("continuation").path("followupQuery").asText())
                .startsWith("impact '" + ORIGIN + "' --max-results 100 --max-response-size 1000000 --cursor ");
    }

    @Test
    void aDeferredPageOverTheHardBoundIsTruncatedAtTheDefaultReadAndWholeWithAnOverride() throws Exception {
        // read_cached_result re-applies the originating 65,536-byte bound unless the read passes
        // maxResponseSize (pre-existing). Parity through the cache therefore holds only within that bound.
        RetrievalService service = indexed(401, "x".repeat(400));
        MaddSeamTestSupport served = servedOver(service);
        Map<String, Object> args = Map.of("artifactId", ORIGIN, "maxResults", 400, "maxResponseSize", 1_000_000);
        String canonical = io.effective.retrieval.core.runtime.output.ResponseJson.toJson(ImpactTool.toPayload(
                new ImpactTool(new McpRetrievalFacade(service)).handle(args), null));
        assertThat(canonical.getBytes(java.nio.charset.StandardCharsets.UTF_8).length)
                .isGreaterThan(BOUND).isLessThanOrEqualTo(READER_BOUND);

        JsonNode envelope = served.call("impact", withPolicy(args, "auto"));
        String handle = envelope.path("resultHandle").asText();
        JsonNode atDefault = served.call("read_cached_result", Map.of("resultHandle", handle));
        String overridden = served.callText("read_cached_result", Map.of("resultHandle", handle,
                "maxResponseSize", 10_000_000));

        assertThat(envelope.path("status").asText()).isEqualTo("deferred");
        assertThat(atDefault.path("truncation").isObject()).isTrue();
        assertThat(atDefault.path("impacted").size()).isBetween(1, 399);
        ImpactRowCarrierTest.assertPosition(atDefault, 401, 0, atDefault.path("impacted").size());
        assertThat(overridden).isEqualTo(canonical);
        assertThat(McpEntrypointFixture.JSON.readTree(overridden).path("continuation").path("followupQuery").asText())
                .startsWith("impact '" + ORIGIN + "' --max-results 400 --max-response-size 1000000 --cursor ");
    }

    @Test
    void aDeferredPageOverTheReadersOwnBoundIsTruncatedEvenWithAnOverride() throws Exception {
        RetrievalService service = indexed(1001, "z".repeat(600));
        MaddSeamTestSupport served = servedOver(service);
        Map<String, Object> args = Map.of("artifactId", ORIGIN, "maxResults", 1000, "maxResponseSize", 10_000_000);
        String canonical = io.effective.retrieval.core.runtime.output.ResponseJson.toJson(ImpactTool.toPayload(
                new ImpactTool(new McpRetrievalFacade(service)).handle(args), null));
        assertThat(canonical.getBytes(java.nio.charset.StandardCharsets.UTF_8).length).isGreaterThan(READER_BOUND);

        JsonNode envelope = served.call("impact", withPolicy(args, "auto"));
        String overridden = served.callText("read_cached_result", Map.of("resultHandle",
                envelope.path("resultHandle").asText(), "maxResponseSize", 10_000_000));

        assertThat(envelope.path("status").asText()).isEqualTo("deferred");
        assertThat(overridden.getBytes(java.nio.charset.StandardCharsets.UTF_8).length)
                .isLessThanOrEqualTo(READER_BOUND);
        JsonNode bounded = McpEntrypointFixture.JSON.readTree(overridden);
        assertThat(bounded.path("truncation").isObject()).isTrue();
        assertThat(bounded.path("impacted").size()).isBetween(1, 999);
        ImpactRowCarrierTest.assertPosition(bounded, 1001, 0, bounded.path("impacted").size());
    }

    private static Map<String, Object> withPolicy(Map<String, Object> args, String policy) {
        Map<String, Object> out = new java.util.HashMap<>(args);
        out.put("deliveryPolicy", policy);
        return out;
    }

    @Test
    @SuppressWarnings("unchecked")
    void aServedTextHonestZeroShowsItsSearchSourceRemedy() throws Exception {
        for (String format : List.of("markdown", "plain")) {
            Map<String, Object> page = (Map<String, Object>) SchemaConformanceFixture.shared()
                    .invoke("impact", Map.of("artifactId", "java.class:example.GreeterTest", "responseFormat", format));
            String rendered = String.valueOf(page.get("rendered"));

            assertThat(rendered).contains("No impacted artifacts found.\n")
                    .contains("- impact.no_dependents: java.class:example.GreeterTest and its 1 declared member"
                            + " have no recorded dependents.")
                    .contains("\n  - remedy: Use search_source to find references to the type that no link"
                            + " records.\n")
                    .doesNotContain("linkTypeFilter");
        }
    }

    private static MaddSeamTestSupport servedOver(RetrievalService service) {
        MaddSeamTestSupport served = new MaddSeamTestSupport();
        ImpactTool tool = new ImpactTool(new McpRetrievalFacade(service));
        served.register("impact", BOUND, in -> ImpactTool.toPayload(tool.handle(in), null));
        return served;
    }

    /** {@code callers} methods call ORIGIN; {@code padding} lengthens each caller id. */
    private RetrievalService indexed(int callers, String padding) {
        List<Artifact> artifacts = new ArrayList<>(List.of(artifact(ORIGIN, "run")));
        List<Link> links = new ArrayList<>();
        for (int i = 0; i < callers; i++) {
            String caller = "java.method:q.C%03d%s#c()".formatted(i, padding);
            artifacts.add(artifact(caller, "c"));
            links.add(link(caller, ORIGIN));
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

    private static Artifact artifact(String id, String name) {
        String file = "src/F" + Math.abs(id.hashCode()) + ".java";
        Evidence evidence = new Evidence("followup-fixture", file, 1, 9, name, "fixture", Confidence.EXACT);
        return new Artifact(id, "java.method", "p", name, id.substring(id.indexOf(':') + 1), "summary " + name,
                "search " + name, file + ":L1-L9", Map.of(), "followup-fixture", "generation-1", List.of(evidence));
    }

    private static Link link(String sourceId, String targetId) {
        Evidence evidence = new Evidence("followup-fixture", "src/link.java", 1, 1, "calls", "fixture",
                Confidence.EXACT);
        return new Link(sourceId + "|calls|" + targetId, sourceId, targetId, "calls", Confidence.EXACT,
                "fixture", Map.of(), "followup-fixture", "generation-1", List.of(evidence));
    }
}
