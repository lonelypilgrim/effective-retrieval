package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.api.model.*;
import io.effective.retrieval.core.runtime.index.*;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.recommendtests.*;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.*;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.tools.RecommendTestsTool;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Persisted model facts, not a claim about extracting giant physical Java identifiers. */
public class RecommendationDeliverySafetyTest {
    public static final String GEN = "generation-427";
    public static final ObjectMapper JSON = new ObjectMapper();
    @TempDir Path root;

    @Test
    void compactFittingFiftyRowsAreNotPrematurelyDiscarded() throws Exception {
        try (Fixture f = fixture(root, 3000, 0, 50)) {
            Map<String, Object> expected = expectedComplete(f.ids().getFirst(), 50);
            String exact = ResponseJson.toJson(expected);
            assertThat(bytes(exact)).isLessThan(262144);
            Map<String, Object> actual = f.tool().handle(query(f.ids()));
            assertThat(rows(JSON.valueToTree(actual), "directEvidenceTests")).hasSize(50);
            assertThat(rows(JSON.valueToTree(actual), "directEvidenceTests"))
                    .containsExactlyElementsOf(rows(JSON.valueToTree(expected), "directEvidenceTests"));
            assertThat(actual.get("totalDistinct")).isEqualTo(50);
            assertThat(actual.get("omittedCount")).isEqualTo(0);
            assertThat(ResponseJson.toJson(actual)).isEqualTo(exact);
            assertThat(f.service().recommendTests(f.ids(), false, 50).totalDistinct()).isEqualTo(50);
        }
    }

    @Test
    void giantGapEnvelopeRefusesWithoutErasingKnownTests() throws Exception {
        try (Fixture f = fixture(root, 0, 49, 50)) {
            Map<String, Object> out = f.tool().handle(query(f.ids()));
            assertRefusal(JSON.valueToTree(out), "envelope_too_large", 50, 49, 0);
            assertThat(bytes(ResponseJson.toJson(out))).isLessThanOrEqualTo(262144);
            RecommendTestsResult shared = f.service().recommendTests(f.ids(), false, 50);
            assertThat(shared.ok()).isFalse();
            assertThat(shared.status()).isEqualTo("recommend_tests.delivery_refused");
            RecommendTestsResult noManifest = new RecommendTestsService().recommend(root, f.ids(), false, 50,
                    new GraphSnapshotStore());
            assertThat(RecommendTestsTool.toPayload(noManifest)).isEqualTo(out);
        }
    }

    @Test
    void realRecallDiagnosticsAreAttachedBeforeTheFinalSizeDecision() throws Exception {
        List<Artifact> artifacts = new ArrayList<>(); List<Link> links = new ArrayList<>();
        List<String> ids = new ArrayList<>();
        String test = "test.junit.method:pkg.Tests#naming()";
        artifacts.add(artifact(test, "test.junit.method", "naming", "app/src/test/java/Tests.java"));
        for (int i = 0; i < 50; i++) {
            String id = "java.class:pkg.Subject%02d".formatted(i) + "界".repeat(800);
            ids.add(id); artifacts.add(artifact(id, "java.class", "Subject" + i, "app/src/main/java/Subject.java"));
            links.add(link(test, id, "tests", Confidence.HEURISTIC));
        }
        Diagnostic signal = new Diagnostic("fixture.recall_incomplete", DiagnosticSeverity.WARN,
                "Persisted incomplete test-link extraction", List.of(), null, List.of(),
                "Inspect extraction diagnostics", GEN, "fixture");
        try (Fixture f = persist(root, artifacts, links, ids, List.of(signal))) {
            RecommendTestsResult withoutRecall = new RecommendTestsReadModel().recommend(f.snapshot(), ids, false, 50);
            assertThat(withoutRecall.directEvidenceTests()).hasSize(1);
            assertThat(withoutRecall.coverageGaps()).isEmpty();
            assertThat(bytes(ResponseJson.toJson(RecommendTestsTool.toPayload(withoutRecall)))).isLessThan(262144);
            Map<String, Object> out = f.tool().handle(query(ids));
            assertRefusal(JSON.valueToTree(out), "envelope_too_large", 1, 0, 50);
            assertThat(bytes(ResponseJson.toJson(out))).isLessThanOrEqualTo(262144);
            assertThat(((Map<?, ?>) out.get("delivery")).get("omittedFields").toString()).contains("recallDiagnostics");
        }
    }

    @Test
    void fittingRowsAndLegacyIgnoredCursorRemainByteIdentical() throws Exception {
        try (Fixture f = fixture(root, 0, 0, 3)) {
            Map<String, Object> args = query(f.ids());
            String actual = ResponseJson.toJson(f.tool().handle(args));
            assertThat(actual).isEqualTo(ResponseJson.toJson(expectedComplete(f.ids().getFirst(), 3)));
            args.put("cursor", "after=not-a-real-test");
            assertThat(ResponseJson.toJson(f.tool().handle(args))).isEqualTo(actual);
            assertThat(f.tool().handle(query(List.of())).get("status")).isEqualTo("validation.empty_artifact_ids");
        }
    }

    public static Map<String, Object> query(List<String> ids) {
        return new LinkedHashMap<>(Map.of("artifactIds", ids, "includeExtended", false));
    }

    public static Fixture fixture(Path root, int targetPadding, int gaps, int tests) throws Exception {
        String target = "java.method:pkg.Target#work" + "界".repeat(targetPadding) + "()";
        List<Artifact> artifacts = new ArrayList<>(); List<Link> links = new ArrayList<>();
        List<String> ids = new ArrayList<>(); ids.add(target);
        artifacts.add(artifact(target, "java.method", "work", "app/src/main/java/Target.java"));
        for (int i = 0; i < tests; i++) {
            String test = testId(i);
            artifacts.add(artifact(test, "test.junit.method", "test" + i, "app/src/test/java/Tests.java"));
            links.add(link(test, target, "calls", Confidence.INFERRED));
        }
        for (int i = 0; i < gaps; i++) {
            String id = "java.method:pkg.Gap%03d#".formatted(i) + "界".repeat(1500);
            ids.add(id); artifacts.add(artifact(id, "java.method", "gap" + i, "app/src/main/java/Gap.java"));
        }
        return persist(root, artifacts, links, ids, List.of());
    }

    static Fixture persist(Path root, List<Artifact> artifacts, List<Link> links, List<String> ids,
                           List<Diagnostic> signals) throws Exception {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch(); lucene.index(artifacts, GEN);
        GraphSnapshotStore store = new GraphSnapshotStore(); GraphSnapshot snapshot = store.build(GEN, GEN, artifacts, links);
        store.save(IndexingCoordinator.graphSnapshotPath(root), snapshot);
        IndexingManifestStore manifests = new IndexingManifestStore();
        manifests.save(IndexingCoordinator.manifestPath(root), new IndexingManifest(GEN, artifacts.size(), Map.of(),
                List.of(), signals, "2026-11-10T00:00:00Z"));
        RetrievalService service = new RetrievalService(null, lucene, new GraphTraversalService(), store, manifests, root);
        return new Fixture(service, new RecommendTestsTool(new McpRetrievalFacade(service)), snapshot, List.copyOf(ids));
    }

    static Artifact artifact(String id, String kind, String name, String path) {
        return new Artifact(id, kind, "app", name, name, name, name, path, Map.of(), "fixture", GEN,
                List.of(new Evidence("fixture", path, 1, 2, "decl", "fixture", Confidence.EXACT)));
    }
    static Link link(String source, String target, String type, Confidence confidence) {
        return new Link(type + source + target, source, target, type, confidence, "link", Map.of(), "fixture", GEN,
                List.of(new Evidence("fixture", "Links.java", 1, 2, "link", "fixture", confidence)));
    }
    static String testId(int index) { return "test.junit.method:pkg.Tests#test%03d()".formatted(index); }

    /** Literal independent projection for this fixed graph; no call to the producer/packer to derive expected rows. */
    public static Map<String, Object> expectedComplete(String target, int count) {
        List<Map<String, Object>> tests = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("testId", testId(i)); row.put("testClass", "pkg.Tests"); row.put("method", "test" + i);
            row.put("selector", "Tests#test" + i); row.put("tier", "call-evidence"); row.put("confidence", "INFERRED");
            // Explicit association order matches the documented map projection, not Map.of iteration order.
            Map<String, Object> association = new LinkedHashMap<>(); association.put("artifactId", target);
            association.put("tier", "call-evidence"); row.put("coversArtifacts", List.of(association));
            row.put("sourcePath", "app/src/test/java/Tests.java"); row.put("module", "app");
            row.put("command", "./mvnw -pl app test -Dtest=Tests#test" + i); row.put("itHint", null); tests.add(row);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "ok"); out.put("recoveryHint", null); out.put("changeSet", List.of(target));
        out.put("directEvidenceTests", tests); out.put("extendedTests", List.of()); out.put("coverageGaps", List.of());
        out.put("countsByTier", Map.of("call-evidence", count)); out.put("totalDistinct", count);
        out.put("omittedByTier", Map.of()); out.put("truncated", false); out.put("omittedCount", 0);
        out.put("radiusTruncated", false); out.put("radiusOmittedCount", 0); out.put("followupHandle", null);
        out.put("caveat", RecommendTestsResult.CAVEAT); out.put("artifactGenerationId", GEN); out.put("graphGenerationId", GEN);
        return out;
    }
    public static int bytes(String text) { return text.getBytes(StandardCharsets.UTF_8).length; }
    public static List<JsonNode> rows(JsonNode payload, String key) {
        List<JsonNode> out = new ArrayList<>();
        for (JsonNode raw : payload.path(key)) {
            ObjectNode row = JSON.createObjectNode();
            payload.path(key + "Defaults").fields().forEachRemaining(e -> row.set(e.getKey(), e.getValue()));
            raw.fields().forEachRemaining(e -> row.set(e.getKey(), e.getValue()));
            if (row.has("coversArtifactsDefaults")) {
                List<JsonNode> covers = rows(row, "coversArtifacts"); row.set("coversArtifacts", JSON.valueToTree(covers));
                row.remove("coversArtifactsDefaults");
            }
            out.add(row);
        }
        return out;
    }
    public static void assertRefusal(JsonNode out, String reason, int known, int gaps, int recall) {
        assertThat(out.path("status").asText()).isEqualTo("recommend_tests.delivery_refused");
        assertThat(out.path("caveat").asText()).isEqualTo(RecommendTestsResult.CAVEAT);
        for (String key : List.of("directEvidenceTests", "extendedTests", "coverageGaps", "countsByTier", "totalDistinct", "followupHandle"))
            assertThat(out.has(key)).as(key).isFalse();
        JsonNode d = out.path("delivery"); assertThat(d.path("reason").asText()).isEqualTo(reason);
        assertThat(d.path("materializedTests").asInt(-1)).isEqualTo(known);
        assertThat(d.path("returnedTests").asInt(-1)).isZero();
        assertThat(d.path("byteOmittedCount").asInt(-1)).isEqualTo(known);
        assertThat(d.path("coverageGapCount").asInt(-1)).isEqualTo(gaps);
        assertThat(d.path("recallDiagnosticCount").asInt(-1)).isEqualTo(recall);
    }
    public static Fixture pathFixture(Path root, int count, int padding) throws Exception {
        String target = "java.method:pkg.Target#work()";
        List<io.effective.retrieval.core.api.model.Artifact> artifacts = new ArrayList<>();
        List<io.effective.retrieval.core.api.model.Link> links = new ArrayList<>();
        artifacts.add(artifact(target, "java.method", "work", "app/src/main/java/Target.java"));
        for (int i = 0; i < count; i++) {
            String id = testId(i);
            artifacts.add(artifact(id, "test.junit.method", "test" + i, "app/" + i + "界".repeat(padding) + "/src/test/java/Tests.java"));
            links.add(link(id, target, "calls", io.effective.retrieval.core.api.model.Confidence.INFERRED));
        }
        return persist(root, artifacts, links, List.of(target), List.of());
    }

    public record Fixture(RetrievalService service, RecommendTestsTool tool, GraphSnapshot snapshot,
                          List<String> ids) implements AutoCloseable {
        @Override public void close() { service.release(); }
    }
}
