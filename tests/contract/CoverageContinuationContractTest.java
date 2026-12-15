package contract;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.cli.JavaRetrievalCli;
import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.*;
import io.effective.retrieval.core.api.plugin.*;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.GetTestCoverageTool;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CoverageContinuationContractTest {
    static final String SUBJECT = "java.class:demo.Subject";
    static final String GEN = "coverage-fixture";
    static final ObjectMapper JSON = new ObjectMapper();
    static final List<Evidence> SITE = List.of(new Evidence("fixture", "Test.java", 1, 1,
            "witness", "test", Confidence.EXACT, EvidencePrecision.EXACT_LINE));

    @TempDir Path root;

    static String testId(int i) {
        return "test.junit.method:demo.SubjectTest#case" + (1000 + i);
    }

    static Artifact artifact(String id, String name) {
        return new Artifact(id, id.substring(0, id.indexOf(':')), "module", name, name,
                "fixture", name, "Test.java", Map.of(), "fixture", GEN, SITE);
    }

    static class Fixture implements RetrievalPlugin {
        final List<Artifact> artifacts = new ArrayList<>();
        final List<Link> links = new ArrayList<>();

        Fixture(int count) {
            artifacts.add(artifact(SUBJECT, "Subject"));
            for (int i = count - 1; i >= 0; i--) {
                artifacts.add(artifact(testId(i), "test" + i));
                links.add(new Link("case-" + i, testId(i), SUBJECT, "tests", Confidence.HEURISTIC,
                        "naming", Map.of(), "fixture", GEN, SITE));
            }
        }

        public PluginDescriptor descriptor() {
            return new PluginDescriptor("fixture", "0.1.0", List.of(), List.of(), List.of(),
                    List.of(), List.of(), List.of(), List.of(), List.of());
        }

        public List<ArtifactExtractor> artifactExtractors() {
            return List.of((root, context) -> artifacts);
        }

        public List<LinkExtractor> linkExtractors() {
            return List.of(context -> links);
        }
    }

    static RetrievalRuntimeFactory indexed(Path root, int count) throws Exception {
        Files.createDirectories(root.resolve(".git"));
        Files.writeString(root.resolve("Test.java"), "class Test {}");
        var factory = RetrievalRuntimeFactory.withPlugins(List.of(new Fixture(count)));
        try (var cli = RetrievalCliFacade.withRuntimeFactory(factory)) {
            assertThat(cli.index(root, true).freshness()).isEqualTo("FRESH");
        }
        return factory;
    }

    static JsonNode call(McpRetrievalFacade mcp, Map<String,Object> args) throws Exception {
        var page = new GetTestCoverageTool(mcp).handle(args);
        return JSON.readTree(ResponseJson.toJson(page));
    }

    static String execute(RetrievalCliFacade facade, Path root, String cursor, boolean json) {
        var args = new ArrayList<>(List.of("test-coverage", SUBJECT, "--project-root", root.toString()));
        args.addAll(List.of("--format", json ? "json" : "plain"));
        if (cursor != null) args.addAll(List.of("--cursor", cursor));
        var out = new ByteArrayOutputStream();
        var err = new ByteArrayOutputStream();
        int status = JavaRetrievalCli.execute(args.toArray(String[]::new), facade, new PrintStream(out),
                new PrintStream(err));
        assertThat(status).as(err.toString(StandardCharsets.UTF_8)).isZero();
        return out.toString(StandardCharsets.UTF_8);
    }

    private static void refusal(JsonNode reply, String code) {
        assertThat(reply.path("status").asText()).isEqualTo("test_coverage." + code);
        assertThat(reply.path("subjectId").asText()).isNotBlank();
        assertThat(reply.path("diagnostics").get(0).path("message").asText()).containsIgnoringCase("restart");
        assertThat(reply.path("entries").size()).isZero();
        assertThat(reply.path("pageInfo").hasNonNull("cursor")).isFalse();
        assertThat(reply.hasNonNull("followupHandle")).isFalse();
        assertThat(reply.hasNonNull("testReferences")).isFalse();
    }

    @Test
    void crossClientSharedProjectionAndExplicitRootIsolation() throws Exception {
        Path copy = Files.createDirectory(root.resolve("copy"));
        Path root = Files.createDirectory(this.root.resolve("primary"));
        var factory = indexed(root, 173);
        try (var files = Files.walk(root)) {
            for (Path p : files.toList()) {
                var destination = copy.resolve(root.relativize(p));
                if (Files.isDirectory(p)) Files.createDirectories(destination);
                else Files.copy(p, destination);
            }
        }
        var mcp = McpRetrievalFacade.withRuntimeFactory(factory);
        mcp.switchProject(root);
        var head = call(mcp, Map.of("artifactId", SUBJECT));
        assertThat(head.path("pageInfo").path("total").asInt()).isEqualTo(173);
        assertThat(head.path("entries").size()).isEqualTo(100);
        String cursor = head.path("pageInfo").path("cursor").asText();
        assertThat(cursor).isNotBlank();
        var tail = call(mcp, Map.of("artifactId", SUBJECT, "cursor", cursor));
        assertThat(tail.path("entries").size()).isEqualTo(73);
        assertThat(tail.path("pageInfo").path("returned").asInt()).isEqualTo(73);
        assertThat(tail.path("pageInfo").hasNonNull("cursor")).isFalse();
        assertThat(tail.path("omittedCount").asInt()).isZero();
        assertThat(tail.path("coverageSummary")).isEqualTo(head.path("coverageSummary"));
        for (int i = 0; i < 173; i++) {
            var entry = (i < 100 ? head : tail).path("entries").get(i % 100);
            assertThat(entry.path("targetId").asText()).isEqualTo(testId(i));
        }
        try (var cli = RetrievalCliFacade.withRuntimeFactory(factory)) {
            assertThat(JSON.readTree(execute(cli, root, null, true))).isEqualTo(head);
            assertThat(JSON.readTree(execute(cli, root, cursor, true))).isEqualTo(tail);
            assertThat(execute(cli, root, null, false)).contains("--cursor " + cursor);
            assertThat(execute(cli, root, cursor, false)).contains(testId(172)).doesNotContain(testId(99));
            assertThat(execute(cli, root, "invalid", false)).containsIgnoringCase("restart");
            refusal(JSON.readTree(execute(cli, root, "invalid", true)), "invalid_cursor");
        }
        var cross = call(mcp, Map.of("artifactId", SUBJECT, "projectRoot", copy.toString(), "cursor", cursor));
        refusal(cross, "stale_cursor");
        var freshCopy = call(mcp, Map.of("artifactId", SUBJECT, "projectRoot", copy.toString()));
        assertThat(freshCopy.path("pageInfo").path("cursor").asText()).isNotBlank().isNotEqualTo(cursor);
        assertThat(mcp.bindingKey()).isEqualTo(root.toString());
        assertThat(call(mcp, Map.of("artifactId", SUBJECT, "cursor", cursor))).isEqualTo(tail);
        for (Object bad : List.of(9, false, "", " ", "invalid", "A".repeat(129))) {
            refusal(call(mcp, Map.of("artifactId", SUBJECT, "cursor", bad)), "invalid_cursor");
        }
        var previous = mcp.indexStatus(root).artifactGenerationId();
        Files.writeString(root.resolve("Test.java"), "class Test { int change; }");
        try (var cli = RetrievalCliFacade.withRuntimeFactory(factory)) {
            var published = cli.index(root, true);
            assertThat(published.freshness()).isEqualTo("FRESH");
            assertThat(published.artifactGenerationId()).isNotBlank().isNotEqualTo(previous);
        }
        refusal(call(mcp, Map.of("artifactId", SUBJECT, "cursor", cursor)), "stale_cursor");
        mcp.releaseCallScopedBinding();
    }

    @Test
    void injectedServiceCannotSubstituteItsOwnProjectForAnExplicitRoot() throws Exception {
        Path a = Files.createDirectory(root.resolve("a"));
        Path b = Files.createDirectory(root.resolve("b"));
        var service = indexed(a, 101).create(a);
        var mcp = new McpRetrievalFacade(service);
        try (var cli = new RetrievalCliFacade(service)) {
            var first = call(mcp, Map.of("artifactId", SUBJECT, "projectRoot", a.toString()));
            String token = first.at("/pageInfo/cursor").asText();
            assertThat(token).startsWith("cv1.100.");
            assertThat(JSON.readTree(execute(cli, a, null, true))).isEqualTo(first);
            var wrong = Map.<String,Object>of("artifactId", SUBJECT, "projectRoot", b.toString());
            refusal(call(mcp, wrong), "unverified_index");
            refusal(JSON.readTree(execute(cli, b, null, true)), "unverified_index");
            var resume = new java.util.HashMap<>(wrong);
            resume.put("cursor", token);
            refusal(call(mcp, resume), "stale_cursor");
            refusal(JSON.readTree(execute(cli, b, token, true)), "stale_cursor");
            var correct = call(mcp, Map.of("artifactId", SUBJECT, "cursor", token));
            assertThat(correct.path("status").asText()).isEqualTo("ok");
            assertThat(correct.path("entries").size()).isOne();
            assertThat(JSON.readTree(execute(cli, a, token, true))).isEqualTo(correct);
        } finally {
            service.release();
        }
    }

    @Test
    void missingManifestAfterFirstReadCannotAuthorizeAContinuation() throws Exception {
        var facade = McpRetrievalFacade.withRuntimeFactory(indexed(root, 101));
        facade.switchProject(root);
        var first = call(facade, Map.of("artifactId", SUBJECT));
        var cursor = first.path("pageInfo").path("cursor").asText();
        assertThat(cursor).startsWith("cv1.100.");
        Files.move(IndexingCoordinator.manifestPath(root), root.resolve("held-manifest"));
        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                call(facade, Map.of("artifactId", SUBJECT, "cursor", cursor)))
                .isInstanceOf(io.effective.retrieval.core.runtime.index.IndexAttemptFailure.class);
        facade.releaseCallScopedBinding();
    }

    @Test
    void snapshotOnlyPreservesFittingReadsButCannotMintOrReuseAPosition() throws Exception {
        var graph = new GraphSnapshotStore();
        var path = IndexingCoordinator.graphSnapshotPath(root);
        Files.createDirectories(path.getParent());
        var store = new IndexingManifestStore();
        var service = new RetrievalService(null, new LuceneArtifactSearch(), new GraphTraversalService(),
                graph, store, root);
        var facade = new McpRetrievalFacade(service);
        var args = Map.<String,Object>of("artifactId", SUBJECT);
        assertThat(call(facade, args).path("status").asText()).isEqualTo("test_coverage.not_indexed");
        Fixture small = new Fixture(1);
        graph.save(path, graph.build(GEN, GEN, small.artifacts, small.links));
        var fitting = call(facade, args);
        assertThat(fitting.path("status").asText()).isEqualTo("ok");
        assertThat(fitting.path("entries").size()).isOne();
        assertThat(fitting.path("pageInfo").hasNonNull("cursor")).isFalse();
        Fixture large = new Fixture(101);
        graph.save(path, graph.build(GEN, GEN, large.artifacts, large.links));
        refusal(call(facade, args), "unverified_index");
        refusal(call(facade, Map.of("artifactId", SUBJECT, "cursor", "cv1.100." + "a".repeat(64))), "stale_cursor");
        store.save(IndexingCoordinator.manifestPath(root), new IndexingManifest("unrelated", 1, Map.of(),
                List.of(), List.of(), "2026-12-13T00:00:00Z"));
        refusal(call(facade, args), "unverified_index");
    }
}
