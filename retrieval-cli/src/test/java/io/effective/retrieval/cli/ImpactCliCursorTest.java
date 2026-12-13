package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.ImpactTool;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Feature 412 (ROADMAP #332): {@code er impact} pages with {@code --cursor}, and the follow-up an
 * answer advertises is a command the CLI runs.
 *
 * <p>Every follow-up is split by a real {@code /bin/sh} (spec TQ-001), so the quoting is checked
 * against the shell rather than against this test's idea of it. Every chain is walked to its last
 * page (TQ-002), because a single page two cannot show an offset that drifts.
 */
class ImpactCliCursorTest {
    private static final String ORIGIN = "java.method:p.Target#run()";
    private static final List<String> DIRECT = List.of("java.method:p.A#a()", "java.method:p.B#b()",
            "java.method:p.C#c()");
    private static final String FAR = "java.method:p.D#d()";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    Path projectRoot;

    @ParameterizedTest
    @ValueSource(ints = {1, 2})
    void theAdvertisedFollowupsWalkEveryPageExactlyOnce(int pageSize) throws Exception {
        RetrievalCliFacade cli = new RetrievalCliFacade(indexed(ORIGIN));
        List<String> unpaged = ids(json(run(cli, "impact", ORIGIN, "--format", "json")));
        assertThat(unpaged).containsExactly(DIRECT.get(0), DIRECT.get(1), DIRECT.get(2), FAR);

        List<String> walked = new ArrayList<>();
        int pages = 0;
        JsonNode page = json(run(cli, "impact", ORIGIN, "--max-results", String.valueOf(pageSize),
                "--format", "json"));
        int lastOffset = 0;
        while (true) {
            pages++;
            // A dropped cursor would serve page one forever; fail on the first repeat instead of looping.
            assertThat(pages).as("pages walked").isLessThanOrEqualTo(unpaged.size());
            walked.addAll(ids(page));
            JsonNode continuation = page.path("continuation");
            if (!continuation.path("hasMore").asBoolean(false)) {
                break;
            }
            assertThat(continuation.path("offset").asInt()).as("offset advances").isGreaterThan(lastOffset);
            lastOffset = continuation.path("offset").asInt();
            List<String> argv = shellSplit(continuation.path("followupQuery").asText());
            argv.add("--format");
            argv.add("json");
            page = json(run(cli, argv.toArray(String[]::new)));
        }

        assertThat(walked).containsExactlyElementsOf(unpaged);
        assertThat(new LinkedHashSet<>(walked)).hasSameSizeAs(walked);
        assertThat(pages).isEqualTo((unpaged.size() + pageSize - 1) / pageSize);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2})
    void eachCliPageIsTheMcpPageForTheSameCursor(int pageSize) throws Exception {
        RetrievalService service = indexed(ORIGIN);
        RetrievalCliFacade cli = new RetrievalCliFacade(service);
        ImpactTool mcp = new ImpactTool(new McpRetrievalFacade(service));
        String cursor = null;
        int compared = 0;
        do {
            List<String> args = new ArrayList<>(List.of("impact", ORIGIN, "--max-results", String.valueOf(pageSize),
                    "--format", "json"));
            Map<String, Object> mcpArgs = new HashMap<>(Map.of("artifactId", ORIGIN, "maxResults", pageSize));
            if (cursor != null) {
                args.add("--cursor");
                args.add(cursor);
                mcpArgs.put("cursor", cursor);
            }
            String cliBytes = run(cli, args.toArray(String[]::new)).stdout().stripTrailing();
            ImpactResult mcpResult = mcp.handle(mcpArgs);
            String mcpBytes = ResponseJson.toJson(ImpactTool.toPayload(mcpResult, cli.edgeTypeRegistry()));
            assertThat(cliBytes).isEqualTo(mcpBytes);
            compared++;
            assertThat(compared).as("pages compared").isLessThanOrEqualTo(4);
            JsonNode continuation = MAPPER.readTree(cliBytes).path("continuation");
            cursor = continuation.path("hasMore").asBoolean(false) ? continuation.path("cursor").asText() : null;
        } while (cursor != null);
        assertThat(compared).isEqualTo((4 + pageSize - 1) / pageSize);
    }

    @Test
    void anInvalidCursorAnswersPageOneWithTheSameWarningAsMcp() throws Exception {
        RetrievalService service = indexed(ORIGIN);
        RetrievalCliFacade cli = new RetrievalCliFacade(service);

        CliTestFixture.Invocation inv = run(cli, "impact", ORIGIN, "--max-results", "1", "--cursor", "not-base64",
                "--format", "json");

        assertThat(inv.exitCode()).isZero();
        JsonNode page = json(inv);
        assertThat(ids(page)).containsExactly(DIRECT.get(0));
        List<String> codes = new ArrayList<>();
        page.path("diagnostics").forEach(d -> codes.add(d.path("code").asText()));
        assertThat(codes).contains("impact.invalid_cursor");
        String mcpBytes = ResponseJson.toJson(ImpactTool.toPayload(new ImpactTool(new McpRetrievalFacade(service))
                .handle(Map.of("artifactId", ORIGIN, "maxResults", 1, "cursor", "not-base64")),
                cli.edgeTypeRegistry()));
        assertThat(inv.stdout().stripTrailing()).isEqualTo(mcpBytes);
    }

    @Test
    void aFollowupCarriesPageOnesControlsSoItPagesTheSameList() throws Exception {
        RetrievalCliFacade cli = new RetrievalCliFacade(indexed(ORIGIN));
        JsonNode page = json(run(cli, "impact", ORIGIN, "--max-depth", "1", "--max-results", "2", "--include-may",
                "--format", "json"));
        String followup = page.path("continuation").path("followupQuery").asText();

        assertThat(followup).startsWith("impact '" + ORIGIN + "' --max-depth 1 --max-results 2 --include-may --cursor ");
        List<String> argv = shellSplit(followup);
        argv.add("--format");
        argv.add("json");
        JsonNode second = json(run(cli, argv.toArray(String[]::new)));

        // Depth 1 holds only the three direct callers; a follow-up that dropped --max-depth would page
        // the depth-8 list and hand back FAR on page two.
        assertThat(ids(second)).containsExactly(DIRECT.get(2));
        assertThat(second.path("continuation").isMissingNode()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"java.class:p.Outer$Inner", "java.method:p.T#run(java.lang.String, int)",
            "java.class:p.It's", "java.method:p.T#m(p.$x)", "java.method:p.T#a`b`"})
    void anIdWithShellSpecialCharactersArrivesIntact(String origin) throws Exception {
        RetrievalCliFacade cli = new RetrievalCliFacade(indexed(origin));
        JsonNode page = json(run(cli, "impact", origin, "--max-results", "1", "--format", "json"));
        String followup = page.path("continuation").path("followupQuery").asText();

        List<String> argv = shellSplit(followup);
        assertThat(argv.subList(0, 2)).containsExactly("impact", origin);
        argv.add("--format");
        argv.add("json");
        CliTestFixture.Invocation inv = run(cli, argv.toArray(String[]::new));
        assertThat(inv.exitCode()).isZero();
        assertThat(ids(json(inv))).containsExactly(DIRECT.get(1));
    }

    @Test
    void facadeBuiltTextAnswersShowNoPlaceholderRemedy() {
        // Opus final review I1: every diagnostic the runtime's generic factory builds, and the single-origin
        // honest zero, carry the same "rebuild the index" placeholder. Rendered through the real facade, a
        // method with no dependents and an invalid cursor must not advise rebuilding a healthy index.
        RetrievalCliFacade cli = new RetrievalCliFacade(indexed(ORIGIN));

        CliTestFixture.Invocation zero = run(cli, "impact", FAR, "--format", "markdown");
        CliTestFixture.Invocation badCursor = run(cli, "impact", ORIGIN, "--max-results", "1", "--cursor", "not-base64",
                "--format", "plain");

        assertThat(zero.exitCode()).isZero();
        assertThat(zero.stdout()).contains("No impacted artifacts found.\n")
                .contains("- impact.no_dependents: " + FAR + " has no recorded dependents.\n")
                .doesNotContain("remedy").doesNotContain("rebuild the index").doesNotContain("linkTypeFilter");
        assertThat(badCursor.stdout()).contains("- impact.invalid_cursor: ").doesNotContain("rebuild the index");
    }

    private static CliTestFixture.Invocation run(RetrievalCliFacade cli, String... args) {
        return CliTestFixture.run(cli, args);
    }

    private static JsonNode json(CliTestFixture.Invocation inv) throws IOException {
        assertThat(inv.exitCode()).as(inv.stderr()).isZero();
        return MAPPER.readTree(inv.stdout());
    }

    private static List<String> ids(JsonNode payload) {
        List<String> ids = new ArrayList<>();
        payload.path("impacted").forEach(row -> ids.add(row.path("id").asText()));
        return ids;
    }

    /** The shell's own word split of {@code command}: one argument per line from {@code printf}. */
    private static List<String> shellSplit(String command) throws IOException, InterruptedException {
        assertThat(command).doesNotContain("\n");
        Process process = new ProcessBuilder("/bin/sh", "-c", "printf '%s\\n' " + command)
                .redirectErrorStream(true).start();
        byte[] out = process.getInputStream().readAllBytes();
        assertThat(process.waitFor(10, TimeUnit.SECONDS)).isTrue();
        assertThat(process.exitValue()).isZero();
        String text = new String(out, StandardCharsets.UTF_8);
        return new ArrayList<>(Arrays.asList(text.substring(0, text.length() - 1).split("\n", -1)));
    }

    private RetrievalService indexed(String origin) {
        List<Artifact> artifacts = new ArrayList<>();
        artifacts.add(artifact(origin, origin.substring(0, origin.indexOf(':')), "run"));
        DIRECT.forEach(id -> artifacts.add(artifact(id, "java.method", id.substring(id.indexOf('#') + 1))));
        artifacts.add(artifact(FAR, "java.method", "d"));
        List<Link> links = new ArrayList<>();
        DIRECT.forEach(id -> links.add(link(id, origin, "calls")));
        links.add(link(FAR, DIRECT.get(0), "calls"));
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
        String file = "src/p/F" + Math.abs(id.hashCode()) + ".java";
        Evidence evidence = new Evidence("cursor-fixture", file, 1, 9, name, "fixture", Confidence.EXACT);
        return new Artifact(id, kind, "p", name, id.substring(id.indexOf(':') + 1), "summary " + name,
                "search " + name, file + ":L1-L9", Map.of(), "cursor-fixture", "generation-1", List.of(evidence));
    }

    private static Link link(String sourceId, String targetId, String type) {
        Evidence evidence = new Evidence("cursor-fixture", "src/link.java", 1, 1, type, "fixture", Confidence.EXACT);
        return new Link(sourceId + "|" + type + "|" + targetId, sourceId, targetId, type, Confidence.EXACT,
                "fixture", Map.of(), "cursor-fixture", "generation-1", List.of(evidence));
    }
}
