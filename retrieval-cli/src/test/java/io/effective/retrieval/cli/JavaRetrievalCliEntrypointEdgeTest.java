package io.effective.retrieval.cli;

import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class JavaRetrievalCliEntrypointEdgeTest {
    @Test
    void commandNamesRemainStableAndSorted() {
        assertThat(new JavaRetrievalCli().commandNames()).containsExactly(
                "agent-lookup", "agent-project", "agent-route",
                "architecture", // Feature 111 — deterministic one-call architecture overview.
                "check-facts", // Feature 321 — deterministic batch claim verification (mirrors check_facts).
                "cluster-for-artifact", // Feature 059 — clustering-retrieval surface.
                "cluster-info", // Feature 176 — merged clustering surface (mirrors get_cluster_info).
                "describe-cluster", // Feature 059.
                "describe-structure", // Feature 058 — on-demand artifact structure surface.
                "diagnostics",
                "explain",
                "explain-stack-trace", // Feature 193 — stack-trace frame resolution + recommendation.
                "find-unreferenced", // Feature 191 — negative search (no_test/no_incoming/orphan).
                "fix-context", // Feature 086 — evidence-backed change-context for ONE java.method.
                "get",
                "get-fragment", // Feature 149 — source code fragment retrieval.
                "impact",
                "index",
                "link-census", // Feature 371 — operator edge-utilization census.
                "list-clusters", // Feature 059.
                "loc",
                "mcp-trace", // Feature 370 — operator summary of the MCP call trace. Deliberately
                // NOT "trace": that name is the graph path-trace below, and shadowing it would
                // silently change an existing command.
                "plugins",
                "q", // Feature 184 — compact S-expression encoding (compiles to the frozen Layer-1 grammar).
                "recommend-tests", // Feature 152 — change-set test recommender.
                "related-context", // Feature 180 — re-pointed by 194 (F2): the switch case existed but the
                // roster omitted it; 194 adds it so the FR-016 partition covers all 35 dispatchable commands.
                "resolve", // Feature 292 — name→id symbol resolution (mirrors resolve_symbol).
                "risk", // Feature 181 — standalone risk-block operator (CLI-only; same wire as fix-context embed).
                "search",
                "smells", // Feature 236 — bounded structural-smell scan (dependency.cycle/hub/unstable).
                "snapshot", // Feature 094 — committable snapshot export/import.
                "source-search", // Feature 105 — subordinate source-content search.
                "status",
                "structural-search", // Feature 272 — predicate-tree structural attribute search.
                "switch-project", // Feature 107 — explicit active-project binding.
                "test-coverage", // Feature 113 — confidence-labeled test→production coverage.
                "tool-docs", // Feature 177 — CLI parity for MCP get_tool_docs.
                "trace",
                "trace-boundary-flow", // Feature 176 — merged boundary-anchored navigation.
                "trace-from-entrypoint", // Feature 169 — forward navigation from an entrypoint.
                "trace-from-table", // Feature 169 — reverse navigation from a table.
                "traverse", // Feature 050 — configurable BFS for N shortest paths.
                "validate-refactoring"); // Feature 151 — pre-flight contract-safety check.
    }

    @Test
    void searchWithCursorUsesCursorFacadePathAndKeepsBounds() {
        CliEntrypointFixture.CapturingFacade facade = CliEntrypointFixture.facade();

        Invocation invocation = invoke(facade, "search", "order", "--cursor", "next-cursor",
                "--min-score", "0.5", "--max-results", "3", "--max-response-size", "2048");

        assertThat(invocation.exitCode()).isZero();
        assertThat(facade.cursor).isEqualTo("next-cursor");
        assertThat(facade.controls.minScore()).isEqualTo(0.5);
        assertThat(facade.controls.maxResults()).isEqualTo(3);
        assertThat(facade.controls.maxResponseSize()).isEqualTo(2048);
        assertThat(invocation.stdout()).contains("1 ranked result(s)");
    }

    @Test
    void searchRejectsMissingQueryWithoutFacadeCall() {
        CliEntrypointFixture.CapturingFacade facade = CliEntrypointFixture.facade();

        Invocation invocation = invoke(facade, "search", "--kind", "java.class");

        assertThat(invocation.exitCode()).isEqualTo(2);
        assertThat(invocation.stderr()).contains("Missing required argument: query");
        assertThat(facade.searchCalls).isZero();
    }

    @Test
    void searchRejectsMissingOptionValue() {
        Invocation invocation = invoke(CliEntrypointFixture.facade(), "search", "order", "--kind");

        assertThat(invocation.exitCode()).isEqualTo(2);
        assertThat(invocation.stderr()).contains("Missing value for --kind");
        assertThat(invocation.stdout()).isEmpty();
    }

    @Test
    void searchRejectsUnexpectedExtraPositionalArgument() {
        Invocation invocation = invoke(CliEntrypointFixture.facade(), "search", "order", "extra");

        assertThat(invocation.exitCode()).isEqualTo(2);
        assertThat(invocation.stderr()).contains("Unexpected argument: extra");
        assertThat(invocation.stdout()).isEmpty();
    }

    @Test
    void searchRejectsOutOfRangeMinScore() {
        Invocation invocation = invoke(CliEntrypointFixture.facade(), "search", "order", "--min-score", "1.5");

        assertThat(invocation.exitCode()).isEqualTo(2);
        assertThat(invocation.stderr()).contains("Invalid value for --min-score: 1.5");
    }

    @Test
    void indexRoutesProjectRootThroughFacade() {
        CliEntrypointFixture.CapturingFacade facade = CliEntrypointFixture.facade();

        // 126: use --format plain for the text rendering; facade routing is unchanged
        Invocation invocation = invoke(facade, "index", ".", "--format", "plain");

        assertThat(invocation.exitCode()).isZero();
        assertThat(facade.indexCalls).isEqualTo(1);
        assertThat(facade.projectRoot).isEqualTo(java.nio.file.Path.of("."));
        assertThat(invocation.stdout()).contains("artifactGenerationId=artifacts-indexed");
    }

    @Test
    void missingRequiredArgumentsHaveCommandSpecificDiagnostics() {
        assertThat(invoke(CliEntrypointFixture.facade(), "get").stderr())
                .contains("Missing required argument: artifact-id");
        assertThat(invoke(CliEntrypointFixture.facade(), "trace", "from").stderr())
                .contains("Missing required arguments: from-artifact-id to-artifact-id");
        assertThat(invoke(CliEntrypointFixture.facade(), "impact").stderr())
                .contains("Missing required argument: artifact-id");
        // Feature 182: explain generalized to `explain <from> [<to>]`.
        assertThat(invoke(CliEntrypointFixture.facade(), "explain").stderr())
                .contains("Missing required argument: from-artifact-id");
    }

    @Test
    void runtimeFailuresReturnFailureCodeAndStayOnStderr() {
        RetrievalCliFacade facade = new RetrievalCliFacade(new RetrievalService()) {
            @Override
            public io.effective.retrieval.core.api.model.AgentNavigationResponse<io.effective.retrieval.core.api.model.RankedResult> searchForAgent(
                    String query,
                    String kindFilter,
                    String moduleFilter,
                    RetrievalControls controls
            ) {
                throw new IllegalStateException("index unavailable");
            }
        };

        // 126: in JSON mode (default), runtime failures now emit a JSON failure object to stdout
        // Use --format plain to test the non-JSON failure path (stdout stays empty)
        Invocation invocation = invoke(facade, "search", "order", "--format", "plain");

        assertThat(invocation.exitCode()).isEqualTo(1);
        assertThat(invocation.stdout()).isEmpty();
        assertThat(invocation.stderr()).contains("Command failed: index unavailable");
    }

    private static Invocation invoke(RetrievalCliFacade facade, String... args) {
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        int exitCode = JavaRetrievalCli.execute(args, facade,
                new PrintStream(stdout, true, StandardCharsets.UTF_8),
                new PrintStream(stderr, true, StandardCharsets.UTF_8));
        return new Invocation(exitCode, stdout.toString(StandardCharsets.UTF_8), stderr.toString(StandardCharsets.UTF_8));
    }

    private record Invocation(int exitCode, String stdout, String stderr) {
    }
}
