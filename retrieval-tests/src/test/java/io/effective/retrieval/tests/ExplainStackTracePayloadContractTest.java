package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.McpServerMain;
import io.effective.retrieval.mcp.RegisteredToolRoster;
import io.effective.retrieval.mcp.tools.ExplainStackTraceTool;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 193 (FR-026/FR-029/FR-032 — payload↔schema contract) — the SERVED payload conforms to
 * the published {@code explain_stack_trace.schema.json} direct oneOf branch (required keys present
 * on every shape INCLUDING error envelopes — the PC2 verbatim-required idiom; {@code status} never
 * the string {@code "deferred"}; enum-valued fields stay inside the published vocabularies), the
 * suggested follow-up call is schema-valid on the CURRENT surface (the 180 hint rule), and the CLI
 * plain rendering carries the load-bearing verdict lines.
 */
class ExplainStackTracePayloadContractTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir
    Path projectRoot;

    private McpRetrievalFacade indexedFacade() throws Exception {
        Path src = projectRoot.resolve("src/main/java/com/acme/Thing.java");
        Files.createDirectories(src.getParent());
        Files.writeString(src, """
                package com.acme;
                public class Thing {
                  public void go() {
                    int x = 1;
                  }
                }
                """);
        List<RetrievalPlugin> plugins = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get).toList();
        new IndexingCoordinator(new LuceneArtifactSearch(), new GraphSnapshotStore(),
                new IndexingManifestStore(), plugins).index(projectRoot);
        McpRetrievalFacade facade =
                McpRetrievalFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        facade.switchProject(projectRoot);
        return facade;
    }

    private static JsonNode schema() throws Exception {
        try (InputStream in = McpServerMain.class.getClassLoader()
                .getResourceAsStream("mcp/tools/explain_stack_trace.schema.json")) {
            assertThat(in).isNotNull();
            return JSON.readTree(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    /** Structural branch match mirroring the {@code MaddOutputSchemaOneOfTest} helper semantics. */
    private static boolean matchesBranch(JsonNode payload, JsonNode branch) {
        JsonNode required = branch.path("required");
        for (JsonNode key : required) {
            if (!payload.has(key.asText())) {
                return false;
            }
        }
        JsonNode props = branch.path("properties");
        for (JsonNode key : required) {
            JsonNode constNode = props.path(key.asText()).path("const");
            if (!constNode.isMissingNode()
                    && !constNode.asText().equals(payload.path(key.asText()).asText(null))) {
                return false;
            }
        }
        return true;
    }

    @Test
    void successPayloadMatchesOnlyTheDirectBranchOfThePublishedOneOf() throws Exception {
        McpRetrievalFacade facade = indexedFacade();
        ExplainStackTraceTool tool = new ExplainStackTraceTool(facade);
        // Build the payload PRE-Rule-1 (the schema contract is on the canonical payload; Rule 1's
        // absent≡empty applies at serialization per the house convention).
        Map<String, Object> payload = tool.handle(Map.of("stackTrace",
                "java.lang.RuntimeException: x\n\tat com.acme.Thing.go(Thing.java:3)\n"));
        JsonNode tree = JSON.valueToTree(payload);

        JsonNode oneOf = schema().path("outputSchema").path("oneOf");
        assertThat(matchesBranch(tree, oneOf.get(0))).as("direct payload matches branch 0").isTrue();
        assertThat(matchesBranch(tree, oneOf.get(1)))
                .as("direct payload does NOT match the deferred branch").isFalse();
        assertThat(tree.path("status").asText()).isNotEqualTo("deferred");
    }

    @Test
    void errorEnvelopesStillCarryEveryRequiredDirectBranchKey() throws Exception {
        McpRetrievalFacade facade = indexedFacade();
        ExplainStackTraceTool tool = new ExplainStackTraceTool(facade);
        JsonNode oneOf = schema().path("outputSchema").path("oneOf");

        // invalid_input (blank stackTrace) and a structurally valid zero-frame success both keep
        // the verbatim-required key set (PC2 idiom: ALWAYS emitted, error envelopes included).
        for (String input : new String[] {"   ", "java.lang.OutOfMemoryError: heap\n"}) {
            JsonNode tree = JSON.valueToTree(tool.handle(Map.of("stackTrace", input)));
            for (String key : new String[] {"exceptionChain", "frames", "recommendation",
                    "unmappedSummary", "parseStats"}) {
                assertThat(tree.has(key)).as("'%s' present for input %s", key, input.strip()).isTrue();
            }
            assertThat(matchesBranch(tree, oneOf.get(0))).isTrue();
            assertThat(matchesBranch(tree, oneOf.get(1))).isFalse();
        }
        JsonNode invalid = JSON.valueToTree(tool.handle(Map.of("stackTrace", " ")));
        assertThat(invalid.path("status").asText()).isEqualTo("explain_stack_trace.invalid_input");
        assertThat(invalid.path("diagnostics").get(0).path("code").asText())
                .isEqualTo("explain_stack_trace.invalid_input");
    }

    @Test
    void servedEnumFieldsStayInsideThePublishedVocabularies() throws Exception {
        McpRetrievalFacade facade = indexedFacade();
        ExplainStackTraceTool tool = new ExplainStackTraceTool(facade);
        JsonNode tree = JSON.valueToTree(tool.handle(Map.of("stackTrace", """
                java.lang.RuntimeException: x
                \tat com.acme.Thing.go(Thing.java:3)
                \tat com.acme.Thing.<clinit>(Thing.java:1)
                \tat java.base/java.util.Optional.map(Optional.java:260)
                \tat org.lib.Widget.spin(Widget.java:4)
                \tat com.sun.proxy.$Proxy3.run(Unknown Source)
                """)));
        JsonNode frameProps = schema().path("outputSchema").path("oneOf").get(0)
                .path("properties").path("frames").path("items").path("properties");
        Set<String> statuses = enumValues(frameProps.path("status"));
        Set<String> confidences = enumValues(frameProps.path("confidence"));
        Set<String> reasons = enumValues(frameProps.path("unmappedReason"));
        Set<String> kinds = enumValues(frameProps.path("memberKind"));
        assertThat(statuses).containsExactlyInAnyOrder(
                "exact", "ambiguous_overload", "class_only", "unmapped");
        for (JsonNode frame : tree.path("frames")) {
            assertThat(statuses).contains(frame.path("status").asText());
            assertThat(confidences).contains(frame.path("confidence").asText());
            assertThat(kinds).contains(frame.path("memberKind").asText());
            if (frame.has("unmappedReason")) {
                assertThat(reasons).contains(frame.path("unmappedReason").asText());
            }
        }
        Set<String> recStatuses = enumValues(schema().path("outputSchema").path("oneOf").get(0)
                .path("properties").path("recommendation").path("properties").path("status"));
        assertThat(recStatuses).contains(tree.path("recommendation").path("status").asText());
    }

    @Test
    void suggestedCallIsSchemaValidOnTheCurrentSurface() throws Exception {
        // The 180 hint rule: the suggested tool EXISTS on the surface (Core tier, so present on
        // every tier) and its arguments are a subset of that tool's input schema with the
        // required key satisfied.
        McpRetrievalFacade facade = indexedFacade();
        ExplainStackTraceTool tool = new ExplainStackTraceTool(facade);
        JsonNode tree = JSON.valueToTree(tool.handle(Map.of("stackTrace",
                "java.lang.RuntimeException: x\n\tat com.acme.Thing.go(Thing.java:3)\n")));
        JsonNode call = tree.path("recommendation").path("suggestedCall");
        assertThat(call.isMissingNode()).isFalse();
        String toolName = call.path("tool").asText();
        assertThat(RegisteredToolRoster.full()).contains(toolName);
        assertThat(toolName).isEqualTo("assemble_fix_context");

        JsonNode fixContextInput;
        try (InputStream in = McpServerMain.class.getClassLoader()
                .getResourceAsStream("mcp/tools/" + toolName + ".schema.json")) {
            fixContextInput = JSON.readTree(new String(in.readAllBytes(), StandardCharsets.UTF_8))
                    .path("inputSchema");
        }
        Set<String> allowed = new TreeSet<>();
        fixContextInput.path("properties").fieldNames().forEachRemaining(allowed::add);
        List<String> argKeys = new ArrayList<>();
        call.path("arguments").fieldNames().forEachRemaining(argKeys::add);
        assertThat(allowed).containsAll(argKeys);
        for (JsonNode required : fixContextInput.path("required")) {
            assertThat(call.path("arguments").has(required.asText()))
                    .as("required arg %s satisfied", required.asText()).isTrue();
        }
        assertThat(call.path("arguments").path("artifactId").asText())
                .isEqualTo(tree.path("recommendation").path("artifactId").asText());
    }

    @Test
    void cliPlainFormatRendersTheVerdictAndDiagnosticsConcisely() throws Exception {
        McpRetrievalFacade unused = indexedFacade(); // ensures the index exists for the CLI run.
        io.effective.retrieval.cli.RetrievalCliFacade cli = io.effective.retrieval.cli
                .RetrievalCliFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        cli.switchProject(projectRoot);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int exit = io.effective.retrieval.cli.JavaRetrievalCli.execute(
                new String[] {"explain-stack-trace", "--text",
                        "java.lang.RuntimeException: x\n\tat com.acme.Thing.go(Thing.java:3)",
                        "--format", "plain"},
                cli, new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
        assertThat(exit).isEqualTo(0);
        String plain = out.toString(StandardCharsets.UTF_8);
        assertThat(plain).contains("status=ok frames=1 sections=1 unmapped=0");
        assertThat(plain).contains("recommendation: resolved -> java.method:com.acme.Thing#go()");
    }

    private static Set<String> enumValues(JsonNode property) {
        Set<String> out = new TreeSet<>();
        property.path("enum").forEach(n -> out.add(n.asText()));
        return out;
    }
}
