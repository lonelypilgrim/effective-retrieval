package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.structural.Cardinality;
import io.effective.retrieval.core.api.model.structural.MatchStyle;
import io.effective.retrieval.core.api.model.structural.StructuralAttribute;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.ResolveSymbolTool;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 505 (FR-006, T008): the CLI {@code resolve} verb prints the same bytes the MCP tool serves,
 * now that rows carry a non-trivial {@code location}. The existing 292 parity tests compare two
 * service paths through the same projection and use one-line evidence; this one runs the real verb
 * over a synthetic {@code com.acme} index whose rows have distinct line ranges.
 */
class ResolveLocationCliParityTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String GENERATION = "gen-505-cli";
    private static final String SERVICE = "src/main/java/com/acme/OrderService.java";

    @TempDir
    Path projectRoot;

    private RetrievalService service;

    @BeforeEach
    void index() {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.setStructuralAttributeProjection(Map.of("java.method", List.of(new StructuralAttribute(
                "java.method", "containingType", Cardinality.SINGLE, MatchStyle.GLOB, Confidence.EXACT))));
        lucene.index(List.of(
                artifact("java.class:com.acme.OrderService", "java.class", "OrderService", "com.acme.OrderService",
                        3, 40, Map.of()),
                artifact("java.method:com.acme.OrderService#place(Order)", "java.method", "place",
                        "com.acme.OrderService#place(Order)", 12, 20, Map.of("containingType", "com.acme.OrderService")),
                artifact("java.method:com.acme.OrderService#place(Order,int)", "java.method", "place",
                        "com.acme.OrderService#place(Order,int)", 22, 31,
                        Map.of("containingType", "com.acme.OrderService"))), GENERATION);
        service = new RetrievalService(null, lucene, new GraphTraversalService(), new GraphSnapshotStore(),
                new IndexingManifestStore(), projectRoot);
    }

    @Test
    void aUniqueRowWithARealRangePrintsTheMcpBytes() throws Exception {
        String cli = cli("resolve", "--name", "com.acme.OrderService", "--format", "json");

        assertThat(cli).isEqualTo(mcp(Map.of("name", "com.acme.OrderService")));
        JsonNode location = JSON.readTree(cli).path("unique").path("location");
        assertThat(location.path("path").asText()).isEqualTo(SERVICE);
        assertThat(location.path("startLine").asInt()).isEqualTo(3);
        assertThat(location.path("endLine").asInt()).isEqualTo(40);
    }

    @Test
    void candidateRowsPrintTheMcpBytesWithEachRowsOwnRange() throws Exception {
        String cli = cli("resolve", "--name", "OrderService#place", "--format", "json");

        assertThat(cli).isEqualTo(mcp(Map.of("name", "OrderService#place")));
        List<String> ranges = new java.util.ArrayList<>();
        for (JsonNode row : JSON.readTree(cli).path("candidates")) {
            ranges.add(row.path("location").path("startLine").asInt() + "-" + row.path("location").path("endLine").asInt());
        }
        assertThat(ranges).containsExactlyInAnyOrder("12-20", "22-31");
    }

    @Test
    void theMarkdownFormatIsTheSameJson() throws Exception {
        // Plan D9: the verb parses --format but always writes JSON, so the new key needs no renderer.
        assertThat(cli("resolve", "--name", "com.acme.OrderService", "--format", "markdown"))
                .isEqualTo(cli("resolve", "--name", "com.acme.OrderService", "--format", "json"));
    }

    private String cli(String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int code = JavaRetrievalCli.execute(args, new RetrievalCliFacade(service), new PrintStream(out, true,
                StandardCharsets.UTF_8), new PrintStream(new ByteArrayOutputStream()));
        assertThat(code).isZero();
        return out.toString(StandardCharsets.UTF_8).strip();
    }

    private String mcp(Map<String, Object> input) {
        return ResponseJson.toJson(new ResolveSymbolTool(new McpRetrievalFacade(service)).handle(input));
    }

    private static Artifact artifact(String id, String kind, String name, String qn, int start, int end,
            Map<String, Object> fields) {
        Evidence evidence = new Evidence("fixture", SERVICE, start, end, "", "fixture", Confidence.EXACT);
        return new Artifact(id, kind, "acme", name, qn, name + " summary", name, SERVICE, fields, "fixture",
                GENERATION, List.of(evidence));
    }
}
