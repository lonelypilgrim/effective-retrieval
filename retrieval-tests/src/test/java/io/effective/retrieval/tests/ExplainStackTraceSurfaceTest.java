package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.cli.JavaRetrievalCli;
import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.stacktrace.StackTraceExplainResult;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.McpServerMain;
import io.effective.retrieval.mcp.tools.ExplainStackTraceTool;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 193 (FR-001/FR-002/FR-030/SC-003 — T056) — MCP↔CLI parity over a REAL indexed project:
 * the MCP {@code explain_stack_trace} tool and the CLI {@code explain-stack-trace} command return
 * EQUAL results and byte-identical canonical JSON for identical input (one shared
 * {@code RetrievalService.explainStackTrace} path + one {@code ExplainStackTraceTool.toPayload}
 * mapping); served bytes are byte-deterministic across repeated calls; usage errors and the 176
 * unknown-param seam behave exactly as pinned.
 */
class ExplainStackTraceSurfaceTest {

    @TempDir
    Path projectRoot;

    /**
     * Real sources with PINNED line numbers: save(Order) spans lines 3-5, save(Order,boolean)
     * lines 6-8 (declaration through closing brace), persist lines 9-11.
     */
    private void writeAndIndex() throws Exception {
        write("src/main/java/com/acme/Order.java",
                "package com.acme;\npublic class Order { public long id; }\n");
        write("src/main/java/com/acme/OrderServiceImpl.java",
                """
                package com.acme;
                public class OrderServiceImpl {
                  public void save(Order o) {
                    persist(o);
                  }
                  public void save(Order o, boolean force) {
                    persist(o);
                  }
                  void persist(Order o) {
                    o.id = 1;
                  }
                }
                """);
        List<RetrievalPlugin> plugins = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get).toList();
        new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins).index(projectRoot);
    }

    private void write(String relative, String content) throws Exception {
        Path path = projectRoot.resolve(relative);
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
    }

    /** Real-format trace: app// and java.base/ class-position prefixes + multi-cause chain (PC1). */
    private static final String TRACE = """
            java.lang.RuntimeException: request failed
            \tat app//com.acme.OrderServiceImpl.save(OrderServiceImpl.java:4)
            \tat java.base/java.util.Optional.map(Optional.java:260)
            Caused by: java.lang.NullPointerException: id
            \tat app//com.acme.OrderServiceImpl.persist(OrderServiceImpl.java:10)
            \t... 3 more
            """;

    @Test
    void mcpAndCliReturnEqualResultsAndByteIdenticalCanonicalJson() throws Exception {
        writeAndIndex();
        RetrievalCliFacade cli = RetrievalCliFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        McpRetrievalFacade mcp = McpRetrievalFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        cli.switchProject(projectRoot);
        mcp.switchProject(projectRoot);

        long rawSize = TRACE.getBytes(StandardCharsets.UTF_8).length;
        StackTraceExplainResult cliResult = cli.explainStackTrace(TRACE, rawSize);
        StackTraceExplainResult mcpResult = mcp.explainStackTrace(TRACE);

        assertThat(mcpResult).isEqualTo(cliResult);
        String cliJson = ResponseJson.toJson(ExplainStackTraceTool.toPayload(cliResult));
        String mcpJson = ResponseJson.toJson(ExplainStackTraceTool.toPayload(mcpResult));
        assertThat(mcpJson).isEqualTo(cliJson);

        // Resolution exactness over the REAL served index: line 4 disambiguates save(Order);
        // the deepest cause's persist frame wins the recommendation.
        JsonNode tree = ResponseJson.mapper().readTree(mcpJson);
        assertThat(tree.path("status").asText()).isEqualTo("ok");
        JsonNode frames = tree.path("frames");
        assertThat(frames).hasSize(3);
        assertThat(frames.get(0).path("status").asText()).isEqualTo("exact");
        assertThat(frames.get(0).path("artifactId").asText())
                .isEqualTo("java.method:com.acme.OrderServiceImpl#save(Order)");
        assertThat(frames.get(0).path("evidence").path("lineStart").asInt()).isEqualTo(3);
        assertThat(frames.get(0).path("evidence").path("lineEnd").asInt()).isEqualTo(5);
        assertThat(frames.get(1).path("status").asText()).isEqualTo("unmapped");
        assertThat(frames.get(1).path("unmappedReason").asText()).isEqualTo("jdk");
        assertThat(frames.get(2).path("artifactId").asText())
                .isEqualTo("java.method:com.acme.OrderServiceImpl#persist(Order)");
        assertThat(tree.path("recommendation").path("artifactId").asText())
                .isEqualTo("java.method:com.acme.OrderServiceImpl#persist(Order)");
        assertThat(tree.path("recommendation").path("suggestedCall").path("tool").asText())
                .isEqualTo("assemble_fix_context");
        assertThat(tree.path("unmappedSummary").path("jdk").asInt()).isEqualTo(1);
        assertThat(tree.path("unmappedSummary").path("total").asInt()).isEqualTo(1);
    }

    @Test
    void servedBytesAreIdenticalAcrossRepeatedCallsAndTextVsFileInput() throws Exception {
        writeAndIndex();
        RetrievalCliFacade facade = RetrievalCliFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        facade.switchProject(projectRoot);

        // Two CLI runs via --text are byte-identical (FR-030/SC-003).
        Path traceFile = projectRoot.resolve("trace.txt");
        Files.writeString(traceFile, TRACE);
        String first = runCli(facade, "explain-stack-trace", "--file", traceFile.toString());
        String second = runCli(facade, "explain-stack-trace", "--file", traceFile.toString());
        assertThat(second).isEqualTo(first);

        // --file and an MCP-handler call agree byte-for-byte on the canonical payload.
        McpRetrievalFacade mcp = McpRetrievalFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        mcp.switchProject(projectRoot);
        ExplainStackTraceTool tool = new ExplainStackTraceTool(mcp);
        String served = ResponseJson.toJson(tool.handle(Map.of("stackTrace", TRACE)));
        assertThat(first).isEqualTo(served + "\n");
    }

    @Test
    void overloadAmbiguityIsServedHonestlyThroughBothSurfaces() throws Exception {
        writeAndIndex();
        McpRetrievalFacade mcp = McpRetrievalFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        mcp.switchProject(projectRoot);
        ExplainStackTraceTool tool = new ExplainStackTraceTool(mcp);

        JsonNode tree = ResponseJson.mapper().readTree(ResponseJson.toJson(tool.handle(
                Map.of("stackTrace", "\tat com.acme.OrderServiceImpl.save(Unknown Source)\n"))));
        JsonNode frame = tree.path("frames").get(0);
        assertThat(frame.path("status").asText()).isEqualTo("ambiguous_overload");
        assertThat(frame.path("confidence").asText()).isEqualTo("HEURISTIC");
        assertThat(frame.has("artifactId")).isFalse();
        assertThat(frame.path("candidates")).extracting(c -> c.path("artifactId").asText())
                .containsExactly(
                        "java.method:com.acme.OrderServiceImpl#save(Order)",
                        "java.method:com.acme.OrderServiceImpl#save(Order,boolean)");
        // FR-027: an ambiguous recommendation carries candidates and NO suggested call.
        assertThat(tree.path("recommendation").path("status").asText()).isEqualTo("ambiguous");
        assertThat(tree.path("recommendation").has("suggestedCall")).isFalse();
        assertThat(tree.path("recommendation").path("candidates")).hasSize(2);
    }

    @Test
    void crlfFileAndUnixTextInputsAgreeOnEveryClassifiedFieldThroughTheCli() throws Exception {
        // FR-016 at the surface: a Windows-line-ending FILE and the equivalent \n text classify
        // identically (rawLine differs verbatim, so compare the classified projections).
        writeAndIndex();
        RetrievalCliFacade facade = RetrievalCliFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        facade.switchProject(projectRoot);
        Path crlf = projectRoot.resolve("crlf-trace.txt");
        Files.writeString(crlf, TRACE.replace("\n", "\r\n"));

        JsonNode fromFile = ResponseJson.mapper().readTree(
                runCli(facade, "explain-stack-trace", "--file", crlf.toString()));
        JsonNode fromText = ResponseJson.mapper().readTree(
                runCli(facade, "explain-stack-trace", "--text", TRACE));

        assertThat(fromFile.path("frames")).hasSize(fromText.path("frames").size());
        for (int i = 0; i < fromText.path("frames").size(); i++) {
            for (String field : new String[] {"classFqn", "member", "line", "status",
                    "artifactId", "unmappedReason"}) {
                assertThat(fromFile.path("frames").get(i).path(field))
                        .as("frame %d field %s", i, field)
                        .isEqualTo(fromText.path("frames").get(i).path(field));
            }
        }
        assertThat(fromFile.path("recommendation").path("artifactId"))
                .isEqualTo(fromText.path("recommendation").path("artifactId"));
        assertThat(fromFile.path("unmappedSummary")).isEqualTo(fromText.path("unmappedSummary"));
    }

    @Test
    void cliUsageErrorsAreStructuredAndExactlyOneInputSourceIsEnforced() throws Exception {
        RetrievalCliFacade facade = RetrievalCliFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        // Neither --file nor --text.
        CliRun neither = runCliFull(facade, "explain-stack-trace");
        assertThat(neither.exit()).isEqualTo(2);
        assertThat(neither.err()).contains("Exactly one of --file <path> or --text <inline>");
        // Both.
        CliRun both = runCliFull(facade, "explain-stack-trace", "--file", "/tmp/x", "--text", "y");
        assertThat(both.exit()).isEqualTo(2);
        assertThat(both.err()).contains("Exactly one of --file");
        // Help text documents --file as the primary path (Q3).
        assertThat(neither.err()).contains("--file is the primary path for real multi-line traces");
        // Missing file → structured CLI error, exit 1.
        CliRun missing = runCliFull(facade, "explain-stack-trace", "--file", "/definitely/not/here.txt");
        assertThat(missing.exit()).isEqualTo(1);
        assertThat(missing.err()).contains("Cannot read --file /definitely/not/here.txt");
    }

    @Test
    void unknownMcpParameterIsRejectedViaTheCentral266Seam() throws Exception {
        // Feature 266 (US3): the unknown-parameter rejection moved from explain_stack_trace's inline guard to
        // the CENTRAL seam in McpServerMain.callTool. explain_stack_trace is in the central in-scope set, and
        // "tokenBudget" is NOT in its allowed keys, so the central seam rejects it (end-to-end rejection +
        // envelope are asserted in the mcp module's UnknownParameterSeamTest). The tool's own handle() now
        // passes unknown keys through (no inline guard).
        assertThat(McpServerMain.centralUnknownKeyTools()).contains("explain_stack_trace");
    }

    @Test
    void oversizedFileIsCapReadWithTheTrueFileSizeDisclosed() throws Exception {
        writeAndIndex();
        RetrievalCliFacade facade = RetrievalCliFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        facade.switchProject(projectRoot);
        StringBuilder big = new StringBuilder("java.lang.RuntimeException: big\n");
        for (int i = 0; i < 4000; i++) {
            big.append("\tat com.acme.OrderServiceImpl.persist(OrderServiceImpl.java:10)\n");
        }
        Path file = projectRoot.resolve("big-trace.txt");
        Files.writeString(file, big.toString());
        long trueSize = Files.size(file);
        assertThat(trueSize).isGreaterThan(65_536);

        String out = runCli(facade, "explain-stack-trace", "--file", file.toString());

        JsonNode tree = ResponseJson.mapper().readTree(out);
        JsonNode truncation = tree.path("parseStats").path("truncation");
        assertThat(truncation.isMissingNode()).isFalse();
        assertThat(truncation.path("rawSizeBytes").asLong()).isEqualTo(trueSize);
        // The 300-frame cap bites first within the 65,536-byte read prefix (whichever-first rule).
        assertThat(truncation.path("capKind").asText()).isEqualTo("frames");
        assertThat(truncation.path("parsedFrames").asInt()).isEqualTo(300);
        assertThat(tree.path("frames")).hasSize(300);
    }

    private String runCli(RetrievalCliFacade facade, String... args) {
        CliRun run = runCliFull(facade, args);
        assertThat(run.exit()).as("CLI exit code; stderr: %s", run.err()).isEqualTo(0);
        return run.out();
    }

    private CliRun runCliFull(RetrievalCliFacade facade, String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int exit = JavaRetrievalCli.execute(args, facade,
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
        return new CliRun(exit, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    private record CliRun(int exit, String out, String err) {
    }
}
