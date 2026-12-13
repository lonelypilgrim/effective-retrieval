package io.effective.retrieval.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class McpServerMainAsyncIndexProjectTest {
    @TempDir
    Path projectRoot;

    @Test
    void jsonRpcIndexProjectReturnsAsyncPayloadFields() throws Exception {
        write(projectRoot.resolve("pom.xml"), pom());
        DelayedPlugin plugin = new DelayedPlugin();
        McpToolGateway gateway = McpServerMain.gatewayWithRuntimeFactory(
                RetrievalRuntimeFactory.withPlugins(List.of(plugin)), true); // Feature 177: Advanced tier.

        JsonNode result = McpEntrypointFixture.toolCallContent(response(gateway, """
                {"jsonrpc":"2.0","id":"index","method":"tools/call","params":{"name":"manage_project_index","arguments":{"action":"reindex","projectRoot":"%s"}}}
                """.formatted(projectRoot.toString().replace("\\", "\\\\"))));

        assertThat(result.path("state").textValue()).isEqualTo("RUNNING");
        assertThat(result.path("freshness").textValue()).isEqualTo("INDEXING");
        assertThat(result.path("projectRoot").textValue()).isEqualTo(projectRoot.toAbsolutePath().normalize().toString());
        assertThat(result.path("jobId").textValue()).startsWith("index-job-");
        assertThat(result.path("startedAt").textValue()).isNotBlank();
        // 130: absent ≡ null (FR-018) — non-terminal status omits null completedAt/queuePosition.
        assertThat(result.path("completedAt").isMissingNode() || result.path("completedAt").isNull()).isTrue();
        assertThat(result.path("queuePosition").isMissingNode() || result.path("queuePosition").isNull()).isTrue();
        assertThat(result.path("timeInStateSeconds").longValue()).isZero();
        plugin.release();
        // Feature 358 (ROADMAP #222): release() only UNBLOCKS the indexer; the job then writes
        // <projectRoot>/.effective-retrieval on a daemon thread while JUnit deletes the @TempDir.
        AsyncIndexReleaseFixture.awaitTerminal(gateway, projectRoot);
    }

    @Test
    void jsonRpcManageProjectIndexRejectsSnakeProjectRootAlias() throws Exception {
        // Feature 176 (C2/FR-014): the removed project_root snake alias is an unknown key on the
        // consolidated manage_project_index tool → structured invalid_parameters.
        write(projectRoot.resolve("pom.xml"), pom());
        DelayedPlugin plugin = new DelayedPlugin();
        McpToolGateway gateway = McpServerMain.gatewayWithRuntimeFactory(
                RetrievalRuntimeFactory.withPlugins(List.of(plugin)), true); // Feature 177: Advanced tier.

        // async-index-release-exempt: the removed snake_case project_root alias is an unknown key,
        // so the call returns invalid_parameters without ever reaching the coordinator. No job is
        // created, so nothing can write into the @TempDir.
        JsonNode result = McpEntrypointFixture.toolCallContent(response(gateway, """
                {"jsonrpc":"2.0","id":"index","method":"tools/call","params":{"name":"manage_project_index","arguments":{"action":"reindex","project_root":"%s"}}}
                """.formatted(projectRoot.toString().replace("\\", "\\\\"))));

        assertThat(result.path("error").textValue()).isEqualTo("invalid_parameters");
        assertThat(result.path("message").textValue()).contains("project_root");
        plugin.release();
    }

    @Test
    void jsonRpcManageProjectIndexReindexAcceptsCamelProjectRoot() throws Exception {
        // Feature 176: canonical camelCase projectRoot threads through (reindex → RUNNING).
        write(projectRoot.resolve("pom.xml"), pom());
        DelayedPlugin plugin = new DelayedPlugin();
        McpToolGateway gateway = McpServerMain.gatewayWithRuntimeFactory(
                RetrievalRuntimeFactory.withPlugins(List.of(plugin)), true); // Feature 177: Advanced tier.

        JsonNode result = McpEntrypointFixture.toolCallContent(response(gateway, """
                {"jsonrpc":"2.0","id":"index","method":"tools/call","params":{"name":"manage_project_index","arguments":{"action":"reindex","projectRoot":"%s"}}}
                """.formatted(projectRoot.toString().replace("\\", "\\\\"))));

        assertThat(result.path("state").textValue()).isEqualTo("RUNNING");
        assertThat(result.path("projectRoot").textValue()).isEqualTo(projectRoot.toAbsolutePath().normalize().toString());
        plugin.release();
        AsyncIndexReleaseFixture.awaitTerminal(gateway, projectRoot);
    }

    @Test
    void jsonRpcTraverseTargetModeAcceptsCamelArtifactIds() throws Exception {
        // Feature 176: trace_path absorbed into traverse target mode; camelCase fromArtifactId/
        // toArtifactId thread through (unindexed ⇒ not_indexed, NOT traverse.invalid_artifact_id).
        write(projectRoot.resolve("pom.xml"), pom());
        DelayedPlugin plugin = new DelayedPlugin();
        McpToolGateway gateway = McpServerMain.gatewayWithRuntimeFactory(
                RetrievalRuntimeFactory.withPlugins(List.of(plugin)), true); // Feature 177: Advanced tier.

        JsonNode result = McpEntrypointFixture.toolCallContent(response(gateway, """
                {"jsonrpc":"2.0","id":"trace","method":"tools/call","params":{"name":"traverse","arguments":{"fromArtifactId":"a:one","toArtifactId":"a:two"}}}
                """));

        assertThat(result.path("diagnostics")).extracting(JsonNode::asText)
                .doesNotContain("traverse.invalid_artifact_id");
        plugin.release();
    }

    @Test
    void jsonRpcTraverseWithBlankFromReturnsInvalidArtifactIdDiagnostic() throws Exception {
        // Feature 176: a blank fromArtifactId yields traverse.invalid_artifact_id (the absorbed
        // trace_path blank-id guard).
        write(projectRoot.resolve("pom.xml"), pom());
        DelayedPlugin plugin = new DelayedPlugin();
        McpToolGateway gateway = McpServerMain.gatewayWithRuntimeFactory(
                RetrievalRuntimeFactory.withPlugins(List.of(plugin)), true); // Feature 177: Advanced tier.

        JsonNode result = McpEntrypointFixture.toolCallContent(response(gateway, """
                {"jsonrpc":"2.0","id":"trace","method":"tools/call","params":{"name":"traverse","arguments":{"fromArtifactId":""}}}
                """));

        assertThat(result.path("diagnostics")).extracting(JsonNode::asText)
                .contains("traverse.invalid_artifact_id");
        plugin.release();
    }

    private JsonNode response(McpToolGateway gateway, String json) throws Exception {
        return McpEntrypointFixture.responses(McpEntrypointFixture.invoke(
                gateway, McpEntrypointFixture.frame(json)).stdout()).get(0);
    }

    private void write(Path path, String content) throws Exception {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
    }

    private String pom() {
        return """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                </project>
                """;
    }

    private static final class DelayedPlugin implements RetrievalPlugin {
        private final CountDownLatch release = new CountDownLatch(1);

        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("json-fixture", "0.1.0", List.of(), List.of(), List.of("java.class"),
                    List.of(), List.of(), List.of(), List.of(), List.of());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            return List.of((root, context) -> {
                try {
                    if (!release.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("synthetic JSON indexer timed out");
                    }
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(ex);
                }
                return List.of(new Artifact("java.class:sample.JsonFixture", "java.class", "sample",
                        "JsonFixture", "sample.JsonFixture", "JsonFixture", "JsonFixture",
                        "src/main/java/JsonFixture.java:L1-L1", Map.of(), "json-fixture",
                        "fixture-generation", List.of(new Evidence("json-fixture",
                        "src/main/java/JsonFixture.java", 1, 1, "class JsonFixture", "fixture",
                        Confidence.EXACT))));
            });
        }

        void release() {
            release.countDown();
        }
    }
}
