package io.effective.retrieval.cli;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 289 (FR-015/FR-016 / AC-014): CLI {@code search --min-confidence}/{@code --phase} parity
 * with the equivalent MCP {@code search_artifacts} request — same effective {@link
 * io.effective.retrieval.core.api.model.RetrievalControls}, same shared {@link RetrievalService} path,
 * same two diagnostic codes on an unrecognized value. Mirrors {@link CliSearchMcpParityTest}.
 */
class CliSearchMinConfidencePhaseFilterParityTest {

    @TempDir
    Path projectRoot;

    private static final String GEN = "gen-289-cli";

    @Test
    void minConfidenceAndPhaseFlagsProduceAnEnvelopeByteIdenticalToTheEquivalentMcpRequest() throws Exception {
        RetrievalService service = wired();

        // MCP expected bytes: the same query through SearchArtifactsTool with equivalent args.
        SearchArtifactsTool tool = new SearchArtifactsTool(new McpRetrievalFacade(service));
        var mcpResponse = tool.handle(Map.of(
                "query", "OrderService", "minConfidence", "inferred", "phaseFilter", List.of("bm25", "graph")));
        String mcpExpected = ResponseJson.toJson(SearchArtifactsTool.toPayload(mcpResponse, DetailLevel.STANDARD));

        CliTestFixture.Invocation inv = CliTestFixture.run(new RetrievalCliFacade(service),
                "search", "OrderService", "--min-confidence", "inferred", "--phase", "bm25,graph",
                "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        assertThat(inv.stdout().stripTrailing())
                .as("CLI --min-confidence/--phase search JSON must be byte-identical to the MCP payload")
                .isEqualTo(mcpExpected);
    }

    @Test
    void unknownMinConfidenceAndPhaseSurfaceTheSameTwoDiagnosticCodesAsMcp() throws Exception {
        RetrievalService service = wired();

        SearchArtifactsTool tool = new SearchArtifactsTool(new McpRetrievalFacade(service));
        var mcpResponse = tool.handle(Map.of(
                "query", "OrderService", "minConfidence", "bogus", "phaseFilter", List.of("nope")));
        assertThat(mcpResponse.diagnostics())
                .contains(SearchDiagnosticCodes.INVALID_MIN_CONFIDENCE, SearchDiagnosticCodes.INVALID_PHASE);

        CliTestFixture.Invocation inv = CliTestFixture.run(new RetrievalCliFacade(service),
                "search", "OrderService", "--min-confidence", "bogus", "--phase", "nope", "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        assertThat(inv.stdout())
                .contains(SearchDiagnosticCodes.INVALID_MIN_CONFIDENCE)
                .contains(SearchDiagnosticCodes.INVALID_PHASE);
    }

    @Test
    void searchUsageLineDocumentsPhaseAsTheExcludeSet() {
        // FR-015: the usage line must name --phase as an EXCLUDE set (never an include filter).
        // Omitting the required query argument triggers the search usage line on stderr.
        CliTestFixture.Invocation inv = CliTestFixture.run(new RetrievalCliFacade(new RetrievalService()), "search");

        assertThat(inv.stderr()).containsIgnoringCase("exclude");
        assertThat(inv.stderr()).contains("--phase");
        assertThat(inv.stderr()).contains("--min-confidence");
    }

    private RetrievalService wired() {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        Artifact orderService = artifact("java.class:OrderService", "OrderService");
        Artifact bm25Noise = new Artifact("java.method:com.acme.Auth#authorizeUser()", "java.method", "orders",
                "authorizeUser", "com.acme.Auth#authorizeUser",
                "summary authorizeUser", "authorize user lookup OrderService method",
                "src/authorizeUser.java:L1", Map.of(), "test", GEN,
                List.of(new Evidence("test", "src/authorizeUser.java", 1, 1, "authorizeUser", "fixture",
                        Confidence.EXACT)));
        lucene.index(List.of(orderService, bm25Noise), GEN);
        return new RetrievalService(null, lucene, new GraphTraversalService(), new GraphSnapshotStore(),
                new IndexingManifestStore(), projectRoot);
    }

    private static Artifact artifact(String id, String name) {
        Evidence evidence = new Evidence("test", "src/" + name + ".java", 1, 1, name, "fixture",
                Confidence.EXACT);
        return new Artifact(id, "java.class", "orders", name, "com.example." + name, "summary " + name,
                name + " fixture text", "src/" + name + ".java:L1", Map.of(), "test", GEN, List.of(evidence));
    }
}
