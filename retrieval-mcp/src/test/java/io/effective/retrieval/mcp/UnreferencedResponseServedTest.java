package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.tools.FindUnreferencedTool;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Constructed persisted model facts through the real service and MCP; no source-extraction claim. */
public class UnreferencedResponseServedTest {
    static final ObjectMapper JSON = new ObjectMapper();
    static final int LIMIT = 262_144;
    public static final String GENERATION = "generation-426";
    @TempDir Path root;

    @ParameterizedTest
    @ValueSource(strings = {"direct", "cached", "tight", "large"})
    void completeStableSnapshotChainDeliversEveryMatchingIdentityExactlyOnce(String delivery) throws Exception {
        try (Fixture fixture = fixture(root, 60, 1500, false, true)) {
            Map<String, Object> args = query(false);
            List<JsonNode> all = new ArrayList<>();
            int rounds = 0;
            while (true) {
                String text = fetch(fixture, args, delivery);
                JsonNode out = JSON.readTree(text);
                List<JsonNode> rows = expanded(out);
                assertThat(out.path("status").asText()).isEqualTo("ok");
                assertThat(rows).as("oversized pages retain useful complete identities").isNotEmpty();
                assertThat(rows).containsExactlyElementsOf(fixture.expected().subList(all.size(), all.size() + rows.size()));
                all.addAll(rows);
                assertThat(out.path("totalMatched").asInt()).isEqualTo(60);
                assertThat(out.path("omittedCount").asInt()).isEqualTo(60 - all.size());
                assertThat(out.path("generationId").asText()).isEqualTo(GENERATION);
                assertThat(out.path("graphGenerationId").asText()).isEqualTo(GENERATION);
                assertThat(out.path("provenance").path("activePlugins")).isEqualTo(JSON.valueToTree(List.of("fixture-426")));
                assertThat(out.path("provenance").path("evidenceLinkTypes")).isEqualTo(JSON.valueToTree(List.of("calls")));
                assertThat(out.path("cleanNegative").asBoolean()).isFalse();
                assertThat(out.path("caveat").asText()).isEqualTo(io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedReadModel.CAVEAT);
                int bound = delivery.equals("tight") ? 65_536 : LIMIT;
                assertThat(bytes(text)).isLessThanOrEqualTo(bound);
                if (out.has("delivery")) {
                    assertThat(out.path("delivery").path("mode").asText()).isEqualTo("page");
                    assertThat(out.path("delivery").path("remainingMatches").asInt()).isEqualTo(60 - all.size());
                    assertThat(out.path("truncation").path("returnedSize").asInt()).isEqualTo(bytes(text));
                    assertThat(out.path("followUpHints").get(0).path("suggestedParameters"))
                            .isEqualTo(JSON.valueToTree(Map.of("cursor", out.path("nextCursor").asText())));
                }
                rounds++;
                assertThat(rounds).isLessThanOrEqualTo(60);
                if (!out.has("nextCursor")) break;
                var decoded = io.effective.retrieval.core.runtime.unreferenced.UnreferencedCursorCodec.decode(
                        out.path("nextCursor").asText(), GENERATION + ":" + GENERATION);
                assertThat(decoded.lastEmittedArtifactId()).isEqualTo(rows.getLast().path("artifactId").asText());
                args.put("cursor", out.path("nextCursor").asText());
            }
            assertThat(all).containsExactlyElementsOf(fixture.expected());
            assertThat(rounds).isGreaterThan(1);
        }
    }

    @Test
    void noTestContinuationRetainsExplicitProductionOnlyFalse() throws Exception {
        try (Fixture fixture = fixture(root, 30, 1800, true, true)) {
            Map<String, Object> args = query(true);
            Map<String, Object> production = new LinkedHashMap<>(args);
            production.put("productionOnly", true);
            assertThat(fixture.tool().handle(production).get("totalMatched")).isEqualTo(15);
            assertThat(fixture.tool().handle(args).get("totalMatched")).isEqualTo(30);
            List<JsonNode> all = new ArrayList<>();
            for (int calls = 0; calls < 30; calls++) {
                JsonNode out = JSON.readTree(fetch(fixture, args, "cached"));
                List<JsonNode> rows = expanded(out);
                assertThat(rows).isNotEmpty();
                all.addAll(rows);
                assertThat(out.path("provenance").path("activePlugins")).isEqualTo(JSON.valueToTree(List.of("fixture-426")));
                assertThat(out.path("cleanNegative").asBoolean()).isFalse();
                if (!out.has("nextCursor")) break;
                args.put("cursor", out.path("nextCursor").asText());
            }
            assertThat(all).containsExactlyElementsOf(fixture.expected());
        }
    }

    @Test
    void fittingProducerAndHonestEmptyPageKeepExactCompactBytes() throws Exception {
        try (Fixture fixture = fixture(root, 3, 0, false, false)) {
            for (String kind : List.of("java.method", "nothing.matches")) {
                Map<String, Object> args = query(false);
                args.put("kind", kind);
                String expected = ResponseJson.toJson(fixture.tool().handle(args));
                args.put("deliveryPolicy", "direct");
                assertThat(fixture.seam().callText("find_unreferenced", args)).isEqualTo(expected);
            }
        }
    }

    @Test
    void nondefaultFiltersHaveIndependentObservableEffects() throws Exception {
        try (Fixture fixture = fixture(root, 60, 0, false, true)) {
            Map<String, Object> base = query(false);
            assertThat(fixture.tool().handle(base).get("totalMatched")).isEqualTo(60);
            for (String filter : List.of("kind", "module", "path", "linkType")) {
                Map<String, Object> changed = new LinkedHashMap<>(base); changed.remove(filter);
                assertThat(fixture.tool().handle(changed).get("totalMatched")).as(filter)
                        .isEqualTo(filter.equals("linkType") ? 59 : 61);
            }
        }
    }

    @Test
    void partialCleanNegativeAndRealCursorErrorsKeepOriginalSemantics() throws Exception {
        try (Fixture fixture = fixture(root, 60, 1500, false, false)) {
            Map<String, Object> args = query(false); args.put("deliveryPolicy", "direct");
            JsonNode partial = fixture.seam().call("find_unreferenced", args);
            assertThat(partial.path("status").asText()).isEqualTo("ok");
            assertThat(partial.path("cleanNegative").asBoolean()).isTrue();
            assertThat(partial.path("caveat").asText()).isEqualTo(fixture.tool().handle(args).get("caveat"));
            assertThat(partial.path("diagnostics").toString()).contains("find_unreferenced.no_evidence_producers", "find_unreferenced.delivery_truncated");
            for (String cursor : List.of("bad", io.effective.retrieval.core.runtime.unreferenced.UnreferencedCursorCodec.encode("old:old", "id"))) {
                args.put("cursor", cursor);
                JsonNode error = fixture.seam().call("find_unreferenced", args);
                assertThat(error.path("status").asText()).isEqualTo("find_unreferenced.invalid");
                assertThat(error.path("diagnostics").get(0).path("code").asText())
                        .isEqualTo(cursor.equals("bad") ? "find_unreferenced.invalid_cursor" : "find_unreferenced.stale_cursor");
                assertThat(error.has("nextCursor") || error.has("results")).isFalse();
            }
        }
    }

    static String fetch(Fixture f, Map<String, Object> original, String delivery) throws Exception {
        Map<String, Object> args = new LinkedHashMap<>(original);
        args.put("deliveryPolicy", delivery.equals("direct") ? "direct" : "auto");
        String text = f.seam().callText("find_unreferenced", args);
        JsonNode first = JSON.readTree(text);
        if (!first.path("status").asText().equals("deferred")) return text;
        String handle = first.path("resultHandle").asText();
        byte[] saved = f.seam().cache.peek(handle).orElseThrow().compressedBytes().clone();
        int executed = f.calls().get();
        Map<String, Object> read = new LinkedHashMap<>(Map.of("resultHandle", handle, "delivery", "full"));
        if (delivery.equals("tight")) read.put("maxResponseSize", 65_536);
        if (delivery.equals("large")) read.put("maxResponseSize", 400_000);
        text = f.seam().callText("read_cached_result", read);
        assertThat(f.seam().callText("read_cached_result", read)).isEqualTo(text);
        assertThat(f.calls().get()).isEqualTo(executed);
        assertThat(f.seam().cache.peek(handle).orElseThrow().compressedBytes()).containsExactly(saved);
        return text;
    }

    public static Map<String, Object> query(boolean noTest) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("mode", noTest ? "no_test" : "no_incoming");
        if (!noTest) out.put("linkType", "calls");
        out.put("kind", "java.method"); out.put("module", "app"); out.put("path", "src/**");
        out.put("limit", 50);
        if (noTest) out.put("productionOnly", false);
        return out;
    }

    public static Fixture fixture(Path root, int count, int padding, boolean noTest, boolean active) {
        List<Artifact> artifacts = new ArrayList<>(); List<Link> links = new ArrayList<>();
        List<JsonNode> expected = new ArrayList<>();
        String target = "java.method:pkg.Target#covered()";
        artifacts.add(artifact(target, "java.method", "app", "src/main/java/Target.java", "covered", "pkg.Target#covered"));
        for (int i = 0; i < count; i++) {
            String tail = "界".repeat(padding);
            String id = "java.method:pkg.D%03d#method".formatted(i) + tail;
            String name = "method" + i + tail;
            String qualified = "pkg.D%03d#".formatted(i) + name;
            String path = (noTest && i % 2 == 1 ? "src/test/java/" : "src/main/java/") + "D" + i + ".java";
            artifacts.add(artifact(id, "java.method", "app", path, name, qualified));
            expected.add(JSON.valueToTree(Map.of("artifactId", id, "kind", "java.method", "name", name,
                    "qualifiedName", qualified, "module", "app")));
            if (!noTest) links.add(link("call:" + i, id, target, "calls"));
        }
        if (noTest) {
            artifacts.add(artifact("test.junit.method:coverage", "test.junit.method", "app", "src/test/java/Coverage.java", "coverage", "Coverage"));
            links.add(link("coverage", "test.junit.method:coverage", target, "tests"));
        } else {
            artifacts.add(artifact("java.class:excluded", "java.class", "app", "src/main/java/X.java", "X", "X"));
            artifacts.add(artifact("java.method:otherModule", "java.method", "other", "src/main/java/Y.java", "Y", "Y"));
            artifacts.add(artifact("java.method:otherPath", "java.method", "app", "elsewhere/Z.java", "Z", "Z"));
            if (count > 0) links.add(link("declares", target, expected.getFirst().path("artifactId").asText(), "declares"));
        }
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        try {
            lucene.index(artifacts, GENERATION);
            GraphSnapshotStore store = new GraphSnapshotStore();
            store.save(IndexingCoordinator.graphSnapshotPath(root), store.build(GENERATION, GENERATION, artifacts, links));
            IndexingManifestStore manifests = new IndexingManifestStore();
            manifests.save(IndexingCoordinator.manifestPath(root), new IndexingManifest(GENERATION, artifacts.size(),
                    Map.of(), active ? List.of(new io.effective.retrieval.core.runtime.index.PluginStatus("fixture-426", "1", io.effective.retrieval.core.runtime.index.PluginRunStatus.COMPLETED, artifacts.size(), links.size(), List.of())) : List.of(), List.of(), "2026-11-10T00:00:00Z"));
            RetrievalService service = new RetrievalService(null, lucene, new GraphTraversalService(), store, manifests, root);
            PluginDescriptor plugin = new PluginDescriptor("fixture-426", "1", List.of(), List.of(),
                    List.of("java.method", "java.class", "test.junit.method"), List.of("calls", "tests", "declares"),
                    List.of(), List.of(), List.of(), List.of());
            service.withEdgeTypeRegistry(EdgeTypeRegistry.build(List.of(plugin), null));
            FindUnreferencedTool tool = new FindUnreferencedTool(new McpRetrievalFacade(service));
            MaddSeamTestSupport seam = new MaddSeamTestSupport();
            seam.artifactGen = GENERATION; seam.graphGen = GENERATION; seam.binding = root.toString();
            AtomicInteger calls = new AtomicInteger();
            seam.gateway.register(tool.descriptor(), args -> { calls.incrementAndGet(); return tool.handle(args); });
            return new Fixture(service, tool, seam, expected, calls);
        } catch (RuntimeException ex) { lucene.close(); throw ex; }
    }

    private static Artifact artifact(String id, String kind, String module, String path, String name, String qualified) {
        Evidence evidence = new Evidence("fixture-426", path, 1, 3, "declaration", "fixture", Confidence.EXACT);
        return new Artifact(id, kind, module, name, qualified, "declaration", "declaration", path + ":1",
                Map.of(), "fixture-426", GENERATION, List.of(evidence));
    }
    private static Link link(String id, String from, String to, String type) {
        Evidence evidence = new Evidence("fixture-426", "src/main/java/Fixture.java", 2, 3, type, "fixture", Confidence.EXACT);
        return new Link(id, from, to, type, Confidence.EXACT, type, Map.of(), "fixture-426", GENERATION, List.of(evidence));
    }
    static List<JsonNode> expanded(JsonNode page) { return FactResponseBounderTest.expanded(page, "results"); }
    static int bytes(String text) { return text.getBytes(StandardCharsets.UTF_8).length; }
    public record Fixture(RetrievalService service, FindUnreferencedTool tool, MaddSeamTestSupport seam,
                          List<JsonNode> expected, AtomicInteger calls) implements AutoCloseable {
        @Override public void close() { service.release(); }
    }
}
