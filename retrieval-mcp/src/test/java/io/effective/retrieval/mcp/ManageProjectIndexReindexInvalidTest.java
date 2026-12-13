package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.runtime.index.CoverageFixtures;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 345 (T027 = A3) — {@code manage_project_index} reports {@code INVALID} on BOTH actions.
 *
 * <h2>Why both actions, and not just inspect</h2>
 *
 * <p>{@code action=inspect} and {@code action=reindex} render two DIFFERENT objects for one generation:
 * inspect renders the reloaded on-disk manifest, reindex renders whatever {@code indexProject} returned.
 * A verdict joined on only one of them ships a feature where the tool that just ran the index still says
 * {@code FRESH} while the tool that reads it says {@code INVALID} — and the reader has no way to tell
 * which is true. Both go through the same evaluator over the same persisted census, so they cannot
 * disagree.
 *
 * <p>Pipeline-realistic: a real index run over the {@code whole-index-zero} fixture, never a hand-built
 * {@code RetrievalStatus}.
 */
class ManageProjectIndexReindexInvalidTest {

    private static final String ALPHA = "coverage-alpha";

    private static McpToolGateway syncGateway(Path projectRoot) {
        // Embedded (sync-ctor) wiring: manage_project_index renders indexProject's own object rather
        // than an async job envelope, which is the construction A3 is about.
        RetrievalService service = RetrievalRuntimeFactory
                .withPlugins(List.of(CoverageFixtures.readingFrom(ALPHA, List.of("*.java"), "src/main/java")))
                .create(projectRoot);
        return McpServerMain.gatewayForTier(true, new McpRetrievalFacade(service), null);
    }

    private static JsonNode call(McpToolGateway gateway, String arguments) throws Exception {
        String json = """
                {"jsonrpc":"2.0","id":"x","method":"tools/call","params":{"name":"manage_project_index","arguments":%s}}
                """.formatted(arguments);
        return McpEntrypointFixture.toolCallContent(McpEntrypointFixture.responses(
                McpEntrypointFixture.invoke(gateway, McpEntrypointFixture.frame(json)).stdout()).get(0));
    }

    @Test
    void reindexReportsInvalidForAWholeIndexZeroGeneration(@TempDir Path projectRoot) throws Exception {
        CoverageFixtures.copyFixture("whole-index-zero", projectRoot);
        McpToolGateway gateway = syncGateway(projectRoot);

        JsonNode reindex = call(gateway, """
                {"action":"reindex","projectRoot":"%s"}
                """.formatted(projectRoot.toString().replace("\\", "\\\\")));

        assertThat(reindex.path("freshness").textValue()).isEqualTo("INVALID");
    }

    @Test
    void inspectAgreesWithReindexOnTheSameGeneration(@TempDir Path projectRoot) throws Exception {
        CoverageFixtures.copyFixture("whole-index-zero", projectRoot);
        McpToolGateway gateway = syncGateway(projectRoot);

        JsonNode reindex = call(gateway, """
                {"action":"reindex","projectRoot":"%s"}
                """.formatted(projectRoot.toString().replace("\\", "\\\\")));
        JsonNode inspect = call(gateway, "{\"action\":\"inspect\",\"verbose\":true}");

        assertThat(inspect.path("freshness").textValue()).isEqualTo("INVALID");
        assertThat(inspect.path("artifactGenerationId").textValue())
                .isEqualTo(reindex.path("artifactGenerationId").textValue());
        assertThat(codes(inspect)).contains(IndexDiagnosticCodes.COVERAGE_VIOLATION);
    }

    @Test
    void theAsyncInspectPathReportsInvalidToo(@TempDir Path projectRoot) throws Exception {
        // The production MCP wiring. Its inspect payload is built by ManifestStatusReader, NOT by
        // RetrievalService.status() — a third serve-time construction that hard-codes "FRESH" from mere
        // manifest presence. Without the overlay there, the demotion would be invisible on the surface
        // an agent actually polls.
        CoverageFixtures.copyFixture("whole-index-zero", projectRoot);
        McpToolGateway gateway = McpServerMain.gatewayWithRuntimeFactory(RetrievalRuntimeFactory
                .withPlugins(List.of(CoverageFixtures.readingFrom(ALPHA, List.of("*.java"), "src/main/java"))),
                true);

        call(gateway, """
                {"action":"reindex","projectRoot":"%s"}
                """.formatted(projectRoot.toString().replace("\\", "\\\\")));
        JsonNode inspect = awaitTerminal(gateway);

        assertThat(inspect.path("state").textValue()).isEqualTo("SUCCEEDED");
        assertThat(inspect.path("freshness").textValue()).isEqualTo("INVALID");
    }

    private static JsonNode awaitTerminal(McpToolGateway gateway) throws Exception {
        JsonNode latest = null;
        for (int attempt = 0; attempt < 100; attempt++) {
            latest = call(gateway, "{\"action\":\"inspect\",\"verbose\":true}");
            if ("SUCCEEDED".equals(latest.path("state").textValue())) {
                return latest;
            }
            Thread.sleep(100);
        }
        return latest;
    }

    private static List<String> codes(JsonNode payload) {
        return java.util.stream.StreamSupport
                .stream(payload.path("diagnostics").spliterator(), false)
                .map(node -> node.path("code").textValue())
                .toList();
    }
}
