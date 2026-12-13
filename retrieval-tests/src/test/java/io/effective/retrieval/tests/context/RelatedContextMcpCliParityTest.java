package io.effective.retrieval.tests.context;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.JavaRetrievalCli;

import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.runtime.context.RelatedContextRequest;
import io.effective.retrieval.core.runtime.context.RelatedContextResponse;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.AssembleRelatedContextTool;
import io.effective.retrieval.tests.eval.ScorecardFixtureLoader;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Feature 180 (T032/T037) — MCP↔CLI parity (both route the SAME RelatedContextAssembler service path) +
 * the MCP tool's invalid_parameters handling (unknown keys, deferred intents, LLM keys).
 */
class RelatedContextMcpCliParityTest {

    @Test
    void mcpAndCliEmitTheSamePacketForTheSameRequest(@TempDir Path tmp) {
        ScorecardFixtureLoader.loadInto(tmp); // index the fixture on disk

        RetrievalCliFacade cli = RetrievalCliFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
        McpRetrievalFacade mcp = McpRetrievalFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());

        RelatedContextRequest request = RelatedContextRequest.builder("understand loadFoo").build();
        RelatedContextResponse cliResp = cli.assembleRelatedContext(request, tmp);
        RelatedContextResponse mcpResp = mcp.assembleRelatedContext(request, tmp);

        byte[] cliBytes = ResponseJson.toJson(cliResp).getBytes(StandardCharsets.UTF_8);
        byte[] mcpBytes = ResponseJson.toJson(mcpResp).getBytes(StandardCharsets.UTF_8);
        assertThat(cliBytes).isEqualTo(mcpBytes);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1})
    void realCliAndMcpHonorTheSameLinkControl(int maxLinks, @TempDir Path tmp) throws Exception {
        var loaded = ScorecardFixtureLoader.loadInto(tmp);
        try {
            String seed = loaded.constants().fooServiceClass();
            var cli = new RetrievalCliFacade(loaded.service());
            var tool = new AssembleRelatedContextTool(new McpRetrievalFacade(loaded.service()));
            var defaultPacket = (RelatedContextResponse) tool.handle(Map.of(
                    "prompt", "understand loadFoo", "seedArtifactIds", List.of(seed), "maxLinks", 60));
            assertThat(defaultPacket.relationshipPaths()).extracting(path -> path.targetId())
                    .contains(loaded.constants().fooLoadFoo());

            var mcpPacket = (RelatedContextResponse) tool.handle(Map.of(
                    "prompt", "understand loadFoo", "seedArtifactIds", List.of(seed), "maxLinks", maxLinks));
            var stdout = new ByteArrayOutputStream();
            var stderr = new ByteArrayOutputStream();
            int exit;
            try (var out = new PrintStream(stdout, true, StandardCharsets.UTF_8);
                    var err = new PrintStream(stderr, true, StandardCharsets.UTF_8)) {
                exit = JavaRetrievalCli.execute(new String[]{"related-context", "understand loadFoo",
                        "--seeds", seed, "--max-links", Integer.toString(maxLinks), "--format", "json"}, cli, out, err);
            }
            assertThat(exit).isZero();
            assertThat(stderr.toString(StandardCharsets.UTF_8)).isEmpty();
            assertThat(stdout.toString(StandardCharsets.UTF_8)).isEqualTo(ResponseJson.toJson(mcpPacket) + "\n");
            assertThat(mcpPacket.rankedResources()).containsExactlyElementsOf(defaultPacket.rankedResources());
            assertThat(defaultPacket.relationshipPaths().size()).isGreaterThan(1);
            assertThat(mcpPacket.relationshipPaths())
                    .containsExactlyElementsOf(defaultPacket.relationshipPaths().subList(0, maxLinks));
            if (maxLinks == 0) {
                assertThat(mcpPacket.completeness()).isNull();
            } else {
                var wire = ResponseJson.mapper().readTree(stdout.toString(StandardCharsets.UTF_8));
                var completeness = wire.path("completeness");
                assertThat(completeness.path("state").asText()).isEqualTo("truncated");
                var bounds = completeness.path("bounds");
                assertThat(bounds.size()).isEqualTo(1);
                assertThat(bounds.get(0).path("name").asText()).isEqualTo("maxLinks");
                assertThat(bounds.get(0).path("limit").asInt()).isEqualTo(maxLinks);
                assertThat(bounds.get(0).path("relaxable").asBoolean()).isTrue();
            }
        } finally {
            loaded.service().release();
        }
    }

    @Test
    void unknownKeyIsRejectedByTheCentral266Seam() {
        // Feature 266 (US3): the unknown-parameter rejection moved from assemble_related_context's inline guard
        // to the CENTRAL seam in McpServerMain.callTool. The tool is in the central in-scope set; the end-to-end
        // bogusKey rejection + envelope are asserted in the mcp module's UnknownParameterSeamTest.
        assertThat(io.effective.retrieval.mcp.McpServerMain.centralUnknownKeyTools())
                .contains("assemble_related_context");
    }

    @Test
    void deferredIntentIsInvalidParameters() {
        AssembleRelatedContextTool tool = new AssembleRelatedContextTool(
                McpRetrievalFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault()));
        Object out = tool.handle(Map.of("prompt", "x", "intent", "debug"));
        assertThat(((Map<?, ?>) out).get("error")).isEqualTo("invalid_parameters");
    }

    @Test
    void llmRelatedKeyIsRejectedByTheCentral266Seam() {
        // Feature 266 (US3): an LLM-style key (includeLlmSummary) is unknown; the CENTRAL seam rejects it
        // (end-to-end rejection asserted in the mcp module's UnknownParameterSeamTest). assemble_related_context
        // is in the central in-scope set.
        assertThat(io.effective.retrieval.mcp.McpServerMain.centralUnknownKeyTools())
                .contains("assemble_related_context");
    }

    @Test
    void missingPromptIsInvalidParameters() {
        AssembleRelatedContextTool tool = new AssembleRelatedContextTool(
                McpRetrievalFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault()));
        Object out = tool.handle(Map.of("intent", "understand"));
        assertThat(((Map<?, ?>) out).get("error")).isEqualTo("invalid_parameters");
    }
}
