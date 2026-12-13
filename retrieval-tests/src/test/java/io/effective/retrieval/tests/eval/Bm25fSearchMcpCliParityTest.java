package io.effective.retrieval.tests.eval;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.cli.CliJson;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

/**
 * Feature 092 (T026, RC-003) — MCP vs CLI parity for a BM25F doc query, on the REAL committed scorecard
 * corpus (the {@code docs/retrieval-guide.md} heading/codeRefs-vs-body fixture). Both surfaces resolve
 * the query through the SAME {@link RetrievalService#searchArtifactsForAgent} and render through the SAME
 * {@link SearchArtifactsTool#toPayload} choke point, and the CLI renders it through the REAL CLI
 * serialization surface {@link CliJson#writeStrict} (which delegates to {@link ResponseJson#toJson} +
 * exactly one trailing newline), so the ranked output is byte-identical across surfaces. This test PINS
 * that contract — it drives the actual CLI write path to a captured stream rather than re-evaluating the
 * MCP expression, so it FAILS if the CLI path ever diverges — on a doc query whose ranked ordering is the
 * 092 precision win (codeRefs section above body section, both at BM25).
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class Bm25fSearchMcpCliParityTest {

    private static final RetrievalControls CONTROLS = RetrievalControls.defaults();

    private RetrievalService service;

    @BeforeAll
    void loadFixture() throws IOException {
        Path root = Files.createTempDirectory("092-parity-");
        service = ScorecardFixtureLoader.loadInto(root).service();
    }

    @Test
    void mcpAndCliRenderByteIdenticalRankedOutputForADocQuery() {
        AgentNavigationResponse<RankedResult> response =
                service.searchArtifactsForAgent("reindexcorpus", "doc.section", null, CONTROLS);

        // Sanity: the response carries the 092 doc-precision ordering at BM25 (so parity is non-vacuous).
        List<RankedResult> data = response.data();
        assertThat(data).isNotEmpty();
        assertThat(data).allSatisfy(r -> assertThat(r.matchPhase()).isEqualTo(MatchPhase.BM25));
        RankedResult codeRefs = data.stream().filter(r -> r.name().contains("Indexing Pipeline"))
                .findFirst().orElseThrow();
        RankedResult body = data.stream().filter(r -> r.name().contains("Query Execution"))
                .findFirst().orElseThrow();
        assertThat(codeRefs.rank()).isLessThan(body.rank());

        // The MCP payload (what the search_artifacts tool returns via ResponseJson.toJson) and the CLI
        // rendering (driven through the REAL CliJson.writeStrict surface to a captured stream) are
        // byte-identical (modulo the CLI's single trailing newline) for every projection.
        for (DetailLevel projection : List.of(DetailLevel.FULL, DetailLevel.STANDARD)) {
            Object payload = SearchArtifactsTool.toPayload(response, projection);
            String mcp = ResponseJson.toJson(payload);
            String cli = renderViaCli(payload);
            assertThat(cli)
                    .as("CLI and MCP doc-query JSON must be byte-identical for projection " + projection)
                    .isEqualTo(mcp);
            // Non-vacuous: the ranked doc ids appear in the rendered payload, in precision order.
            assertThat(cli.indexOf("indexing-pipeline"))
                    .as("codeRefs section id precedes body section id in the rendered payload")
                    .isLessThan(cli.indexOf("query-execution"));
        }
    }

    /**
     * Drives the REAL CLI strict-JSON write path ({@link CliJson#writeStrict}) to a captured stream and
     * returns the output with the CLI's single trailing newline stripped — so any divergence between the
     * CLI serialization surface and {@link ResponseJson#toJson} is caught.
     */
    private static String renderViaCli(Object payload) {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(buffer, true, StandardCharsets.UTF_8);
        CliJson.writeStrict(out, payload);
        out.flush();
        String written = buffer.toString(StandardCharsets.UTF_8);
        // writeStrict appends exactly one trailing '\n'; strip it for a byte-for-byte compare to toJson.
        return written.endsWith("\n") ? written.substring(0, written.length() - 1) : written;
    }

    @Test
    void rankedOutputIsStableAcrossRepeatedDocQueries() {
        AgentNavigationResponse<RankedResult> first =
                service.searchArtifactsForAgent("reindexcorpus", "doc.section", null, CONTROLS);
        AgentNavigationResponse<RankedResult> second =
                service.searchArtifactsForAgent("reindexcorpus", "doc.section", null, CONTROLS);

        assertThat(idsAndRanks(second)).containsExactlyElementsOf(idsAndRanks(first));
    }

    private static List<String> idsAndRanks(AgentNavigationResponse<RankedResult> response) {
        return response.data().stream()
                .map(r -> r.artifactId() + "#" + r.rank() + "#" + r.matchPhase()).toList();
    }
}
