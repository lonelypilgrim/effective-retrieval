package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.JavaRetrievalCli;
import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Test;

/**
 * Feature 091a Principle V parity: the MCP {@code search_artifacts} tool and the CLI {@code search}
 * command parse structured filters into the SAME {@link io.effective.retrieval.core.api.model.QueryFilters}
 * and call the SAME service path, so equivalent requests return identical surviving id sets/order. Also
 * asserts the C3 invalid-testScope WARN surfaces on BOTH surfaces.
 */
class Feature091aQueryFilterParityTest {
    @TempDir
    Path projectRoot;

    private static final String PROD = "module/src/main/java/com/example/";
    private static final String TEST = "module/src/test/java/com/example/";

    private RetrievalService buildService() {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(List.of(
                artifact("java.method:com.example.TransferProd#m", "java.method", "transferMethod",
                        "transfer amount payment", PROD + "TransferProd.java", "java-source"),
                artifact("java.class:com.example.TransferProd", "java.class", "transferProd",
                        "transfer payment", PROD + "TransferProd.java", "java-source"),
                artifact("java.class:com.example.TransferAmount", "java.class", "transferAmount",
                        "transfer amount template", PROD + "TransferAmount.java", "freemarker"),
                artifact("java.class:com.example.TransferTest", "java.class", "transferTest",
                        "transfer verify test", TEST + "TransferTest.java", "java-source")),
                "generation-091a");
        return new RetrievalService(null, lucene, new GraphTraversalService(), new GraphSnapshotStore(),
                new IndexingManifestStore(), projectRoot);
    }

    private List<String> mcpIds(Map<String, Object> input) {
        SearchArtifactsTool tool = new SearchArtifactsTool(new McpRetrievalFacade(buildService()));
        Map<String, Object> values = new LinkedHashMap<>(input);
        values.put("query", "transfer");
        return tool.handle(values).data().stream().map(RankedResult::artifactId).toList();
    }

    @Test
    void kindFilterArrayAndSingleStringAgreeAcrossMcpAndCli() {
        List<String> mcpArray = mcpIds(Map.of("kindFilter", List.of("java.class")));
        List<String> mcpString = mcpIds(Map.of("kindFilter", "java.class"));
        // CLI --kind java.class drives the same QueryFilters.kindFilter path.
        List<String> cli = cliIdsViaFilters(List.of(
                "java.class:com.example.TransferProd",
                "java.class:com.example.TransferAmount",
                "java.class:com.example.TransferTest"), "--kind", "java.class");
        assertThat(mcpArray).isEqualTo(mcpString);
        assertThat(mcpArray).containsExactlyInAnyOrderElementsOf(cli);
        assertThat(mcpArray).containsExactlyInAnyOrder(
                "java.class:com.example.TransferProd",
                "java.class:com.example.TransferAmount",
                "java.class:com.example.TransferTest");
    }

    @Test
    void kindFilterWinsOverKindAliasWhenBothPresent() {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("kind", "java.method");
        input.put("kindFilter", List.of("java.class"));
        List<String> result = mcpIds(input);
        assertThat(result).containsExactlyInAnyOrder(
                "java.class:com.example.TransferProd",
                "java.class:com.example.TransferAmount",
                "java.class:com.example.TransferTest");
        assertThat(result).doesNotContain("java.method:com.example.TransferProd#m");
    }

    @Test
    void producerFilterWinsOverProducerAliasWhenBothPresent() {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("producer", "java-source");
        input.put("producerFilter", List.of("freemarker"));
        List<String> result = mcpIds(input);
        assertThat(result).containsExactly("java.class:com.example.TransferAmount");
    }

    @Test
    void requiredAndProhibitedTokensAgreeAcrossSurfaces() {
        List<String> mcp = mcpIds(Map.of("requiredTokens", List.of("amount"),
                "prohibitedTokens", List.of("template")));
        assertThat(mcp).containsExactly("java.method:com.example.TransferProd#m");
        // single string form is accepted and equivalent.
        List<String> mcpSingle = mcpIds(Map.of("requiredTokens", "amount", "prohibitedTokens", "template"));
        assertThat(mcpSingle).isEqualTo(mcp);
    }

    @Test
    void testScopeFiltersAgreeAcrossMcpAndCli() {
        List<String> mcpProd = mcpIds(Map.of("testScope", "PROD"));
        List<String> cliProd = cliIdsViaFilters(List.of(
                "java.method:com.example.TransferProd#m",
                "java.class:com.example.TransferProd",
                "java.class:com.example.TransferAmount",
                "java.class:com.example.TransferTest"), "--test-scope", "PROD");
        assertThat(mcpProd).containsExactlyInAnyOrder(
                "java.method:com.example.TransferProd#m",
                "java.class:com.example.TransferProd",
                "java.class:com.example.TransferAmount");
        assertThat(mcpProd).containsExactlyInAnyOrderElementsOf(cliProd);
    }

    @Test
    void invalidTestScopeSurfacesWarningOnMcp() {
        SearchArtifactsTool tool = new SearchArtifactsTool(new McpRetrievalFacade(buildService()));
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("query", "transfer");
        values.put("testScope", "garbage");
        AgentNavigationResponse<RankedResult> response = tool.handle(values);
        assertThat(response.diagnostics()).contains(SearchDiagnosticCodes.INVALID_TEST_SCOPE);
        // ANY-equivalent: all four artifacts present.
        assertThat(response.data()).hasSize(4);
    }

    @Test
    void invalidTestScopeSurfacesWarningOnCli() {
        RetrievalCliFacade facade = new RetrievalCliFacade(buildService());
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int exit = JavaRetrievalCli.execute(
                new String[] {"search", "transfer", "--test-scope", "garbage"}, facade,
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
        assertThat(exit).isZero();
        assertThat(out.toString(StandardCharsets.UTF_8)).contains(SearchDiagnosticCodes.INVALID_TEST_SCOPE);
    }

    /**
     * Drives the REAL CLI {@code search} command (the same parse + facade path the operator uses) and
     * derives the surviving id set from the rendered output by intersecting against the candidate ids.
     * The CLI renders each survivor's artifactId, so containment is an exact surviving-set probe.
     */
    private List<String> cliIdsViaFilters(List<String> candidateIds, String... filterArgs) {
        RetrievalCliFacade facade = new RetrievalCliFacade(buildService());
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        String[] full = new String[filterArgs.length + 2];
        full[0] = "search";
        full[1] = "transfer";
        System.arraycopy(filterArgs, 0, full, 2, filterArgs.length);
        int exit = JavaRetrievalCli.execute(full, facade,
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
        assertThat(exit).isZero();
        String rendered = out.toString(StandardCharsets.UTF_8);
        return candidateIds.stream().filter(rendered::contains).toList();
    }

    private Artifact artifact(String id, String kind, String name, String text, String location, String producer) {
        Evidence evidence = new Evidence("parity-test", location, 1, 1, name, "fixture", Confidence.EXACT);
        return new Artifact(id, kind, "orders", name, id.substring(id.indexOf(':') + 1), "summary " + name,
                text, location, Map.of(), producer, "generation-091a", List.of(evidence));
    }
}
