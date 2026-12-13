package contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.PacketPromptBounds;
import io.effective.retrieval.core.runtime.context.RelatedContextRequest;
import io.effective.retrieval.core.runtime.context.RelatedContextResponse;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.AssembleRelatedContextTool;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 395 (ROADMAP #297) — contracts C8 and C11: ONE site, both surfaces, no second check.
 *
 * <p><b>The prompt is above the ceiling, and that is the whole point of the class.</b> Feature 384
 * established the failure this guards against by moving its guard into the MCP tool and watching four
 * pre-existing parity tests stay green — every one of them used a query far below the threshold. A
 * parity test below this ceiling would prove exactly as little.
 */
class PacketPromptSurfaceParityTest {

    @TempDir
    Path projectRoot;

    private static final String GEN = "gen-395-parity";
    private static final String CODE = "related.prompt_ceiling_exceeded";

    // ============================================================================ C8 — the two surfaces

    @Test
    void bothSurfacesRefuseTheSamePromptIdentically() {
        RetrievalService service = service();
        String prompt = prompt(PacketPromptBounds.CEILING + 1);

        Object mcp = new AssembleRelatedContextTool(new McpRetrievalFacade(service))
                .handle(Map.of("prompt", prompt));
        RelatedContextResponse cli = new RetrievalCliFacade(service)
                .assembleRelatedContext(RelatedContextRequest.builder(prompt).build());

        assertThat(ResponseJson.toJson(mcp))
                .as("the two surfaces reach the same method and must serve the same bytes")
                .isEqualTo(ResponseJson.toJson(cli));
        assertThat(ResponseJson.toJson(mcp)).contains(CODE);
    }

    @Test
    void bothSurfacesServeTheSamePromptIdenticallyJustBelowTheCeiling() {
        // The control. Without it the assertion above would also be satisfied by two surfaces that
        // both refused everything.
        RetrievalService service = service();
        String prompt = prompt(PacketPromptBounds.CEILING);

        Object mcp = new AssembleRelatedContextTool(new McpRetrievalFacade(service))
                .handle(Map.of("prompt", prompt));
        RelatedContextResponse cli = new RetrievalCliFacade(service)
                .assembleRelatedContext(RelatedContextRequest.builder(prompt).build());

        assertThat(ResponseJson.toJson(mcp)).isEqualTo(ResponseJson.toJson(cli));
        assertThat(ResponseJson.toJson(mcp)).doesNotContain(CODE);
        assertThat(cli.rankedResources()).isNotEmpty();
    }

    /**
     * The scan that makes "one site" checkable by reading the tree rather than by trusting the two
     * assertions above — which two surfaces both bypassing the shared method would also satisfy.
     *
     * <p>It targets a second <b>guard</b>, not a second reference: the constant is legitimately read in
     * the refusal factory (filling {@code completeness.bounds[0].limit}) and named in the tool's served
     * sentence, so a scan that failed on "a second mention" could not go green without inlining a magic
     * number.
     */
    @Test
    void theCeilingIsComparedInExactlyOnePlaceInProductionSource() throws IOException {
        List<String> comparisons = new ArrayList<>();
        List<String> magicNumbers = new ArrayList<>();
        // The optional package qualifier is load-bearing: `RetrievalService` writes context and api
        // types fully qualified, so a pattern anchored on the bare class name finds nothing and the
        // "exactly one" assertion becomes "exactly zero", which is a green scan over a guard that
        // could have been deleted.
        String ref = "(?:[\\w.]*\\.)?PacketPromptBounds\\.CEILING";
        Pattern guard = Pattern.compile("[<>]=?\\s*" + ref + "|" + ref + "\\s*[<>]=?");
        // The ceiling's digits with an OPTIONAL underscore between any two of them: Java writes this
        // constant as `25_000`, so a scan built from `String.valueOf(CEILING)` alone would miss a
        // hand-written duplicate spelled the same way the constant is — which is the duplicate this
        // half of the scan exists to catch.
        String digits = String.valueOf(PacketPromptBounds.CEILING)
                .chars().mapToObj(c -> String.valueOf((char) c))
                .reduce((a, b) -> a + "_?" + b).orElseThrow();
        Pattern literal = Pattern.compile("(codePointCount|\\.length\\(\\))[^;]{0,60}[<>]=?\\s*"
                + digits);

        for (Path file : productionSources()) {
            String body = Files.readString(file);
            Matcher m = guard.matcher(body);
            while (m.find()) {
                comparisons.add(file.getFileName() + ": " + m.group());
            }
            Matcher lit = literal.matcher(body);
            while (lit.find()) {
                magicNumbers.add(file.getFileName() + ": " + lit.group());
            }
        }

        assertThat(comparisons)
                .as("exactly one prompt-length comparison against the ceiling, in the one method both "
                        + "surfaces reach")
                .hasSize(1);
        assertThat(comparisons.get(0)).startsWith("RetrievalService.java");
        assertThat(magicNumbers)
                .as("no hand-written length check against the ceiling's value — the duplicate a "
                        + "constant-name scan would miss")
                .isEmpty();
    }

    @Test
    void neitherSurfaceRejectsALongPromptBeforeItReachesTheService() {
        // The MCP tool and the CLI command must not own a length rule of their own. A tool-level
        // rejection would return `invalid_parameters` rather than a packet, and would leave the other
        // surface unbounded — the exact asymmetry FR-009 forbids. BOTH surfaces are exercised: the
        // first version of this test called only MCP, and "neither surface" was then a claim about one.
        RetrievalService service = service();
        String prompt = prompt(PacketPromptBounds.CEILING + 1);

        Object mcp = new AssembleRelatedContextTool(new McpRetrievalFacade(service))
                .handle(Map.of("prompt", prompt));
        assertThat(mcp)
                .as("MCP: a refusal is a packet, not an error envelope")
                .isInstanceOf(RelatedContextResponse.class);
        assertThat(ResponseJson.toJson(mcp)).doesNotContain("invalid_parameters");

        RelatedContextResponse cli = new RetrievalCliFacade(service)
                .assembleRelatedContext(RelatedContextRequest.builder(prompt).build());
        assertThat(cli.diagnostics())
                .as("CLI: the same refusal, reached without any command-local length rule")
                .anyMatch(d -> CODE.equals(d.code()));
        assertThat(ResponseJson.toJson(cli)).doesNotContain("invalid_parameters");
    }

    @Test
    void aBlankPromptOverTheCeilingIsInvalidParametersOnTheMcpTool() {
        // C12's second half, which the clause asserted and no test reached: the MCP tool answers a
        // blank prompt with `invalid_parameters` rather than with a ceiling refusal, however long the
        // whitespace run is.
        //
        // Named for what it does. The first version was called "...OnMcpAndThrowsOnTheCliPath" and
        // its second half constructed `RelatedContextRequest` directly — a verbatim duplicate of
        // `PacketPromptCeilingTest`'s assertion, which is also the only half sabotage (p) reddens. So
        // the record half is dropped here rather than double-counted, and the MCP half gets its own
        // sabotage (t).
        String blank = " ".repeat(PacketPromptBounds.CEILING + 1);

        Object mcp = new AssembleRelatedContextTool(new McpRetrievalFacade(service()))
                .handle(Map.of("prompt", blank));
        assertThat(ResponseJson.toJson(mcp))
                .contains("invalid_parameters")
                .doesNotContain(CODE);
    }

    // ================================================================= C11 — a refusal is a success

    @Test
    void aRefusalIsASuccessfulCallOnBothSurfaces() {
        RetrievalService service = service();
        String prompt = prompt(PacketPromptBounds.CEILING + 1);

        Object mcp = new AssembleRelatedContextTool(new McpRetrievalFacade(service))
                .handle(Map.of("prompt", prompt));
        RelatedContextResponse cli = new RetrievalCliFacade(service)
                .assembleRelatedContext(RelatedContextRequest.builder(prompt).build());

        assertThat(mcp).isInstanceOf(RelatedContextResponse.class);
        assertThat(((RelatedContextResponse) mcp).diagnostics())
                .anyMatch(d -> CODE.equals(d.code()));
        assertThat(cli.diagnostics()).anyMatch(d -> CODE.equals(d.code()));
    }

    // ---------------------------------------------------------------------------------- helpers

    private static List<Path> productionSources() throws IOException {
        Path repo = Path.of("..").toRealPath();
        List<Path> out = new ArrayList<>();
        for (String module : List.of("retrieval-core-api", "retrieval-core-runtime", "retrieval-mcp",
                "retrieval-cli", "retrieval-index-lucene", "retrieval-graph-snapshot")) {
            Path root = repo.resolve(module).resolve("src/main/java");
            if (!Files.isDirectory(root)) {
                continue;
            }
            try (Stream<Path> walk = Files.walk(root)) {
                walk.filter(p -> p.toString().endsWith(".java")).forEach(out::add);
            }
        }
        assertThat(out).as("the scan found production sources to scan").isNotEmpty();
        return out;
    }

    private RetrievalService service() {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        List<Artifact> artifacts = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            artifacts.add(new Artifact("java.method:com.x.Alpha" + i + "#handlePayload()", "java.method",
                    "module", "handlePayload", "java.method:com.x.Alpha" + i + "#handlePayload()",
                    "summary handlePayload", "widgetronic frobnicator payload handler " + i,
                    "src/X.java", Map.of(), "java-source", GEN,
                    List.of(new Evidence("java-source", "src/X.java", 1, 1, "", "fixture",
                            Confidence.EXACT))));
        }
        lucene.index(artifacts, GEN);
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build(GEN, GEN, artifacts, List.of()));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest(GEN, artifacts.size(), Map.of(), List.of(), List.of(),
                        "2026-08-14T00:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore,
                manifestStore, projectRoot);
    }

    private static String prompt(int codePoints) {
        StringBuilder sb = new StringBuilder("NullPointerException in handlePayload\n");
        while (sb.length() < codePoints) {
            sb.append("at com.x.Alpha7.handlePayload(Alpha7.java:42) widgetronic frobnicator payload\n");
        }
        sb.setLength(codePoints);
        assertThat(sb.toString().getBytes(StandardCharsets.UTF_8).length).isEqualTo(codePoints);
        return sb.toString();
    }
}
