package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CallerTargetCoreTest {
    private static String request(int id, Object value) throws Exception {
        var args = Map.of("name", "save", "callerTargets", value);
        return McpEntrypointFixture.frame(McpEntrypointFixture.JSON.writeValueAsString(Map.of(
                "jsonrpc", "2.0", "id", id, "method", "tools/call",
                "params", Map.of("name", "resolve_symbol", "arguments", args))));
    }

    @Test
    void serveValidatesBooleanAndReturnsReverseRecipeWithoutAdvancedTier(@TempDir Path project) throws Exception {
        Path source = Files.createDirectories(project.resolve("src/main/java/p")).resolve("Store.java");
        Files.writeString(source, "package p; public class Store { public void save() {} }");
        var factory = RetrievalRuntimeFactory.localDefault();
        var service = factory.create(project);
        try {
            assertThat(service.indexProject(project).freshness()).isEqualTo("FRESH");
            var gateway = McpServerMain.gatewayForTier(false, new McpRetrievalFacade(service), factory);
            var invocation = McpEntrypointFixture.invoke(gateway,
                    request(1, true) + request(2, "true") + request(3, false));
            assertThat(invocation.exitCode()).isZero();
            var frames = McpEntrypointFixture.responses(invocation.stdout());
            assertThat(frames).hasSize(3);
            var json = McpEntrypointFixture.JSON;
            String text = "/result/content/0/text";
            var selected = json.readTree(frames.get(0).at(text).asText());
            assertThat(selected.path("freshness").asText()).isEqualTo("CURRENT");
            var recipe = selected.at("/unique/callerTarget/traverse");
            assertThat(recipe.path("fromArtifactId").asText()).isEqualTo("java.method:p.Store#save()");
            assertThat(recipe.path("direction").asText()).isEqualTo("reverse");
            assertThat(recipe.at("/linkTypeFilter/0").asText()).isEqualTo("calls");
            assertThat(recipe.path("maxDepth").asInt()).isOne();
            assertThat(recipe.path("maxPaths").asInt()).isEqualTo(10);
            var rejected = json.readTree(frames.get(1).at(text).asText());
            assertThat(rejected.path("code").asText()).isEqualTo("caller.invalid_targets");
            assertThat(rejected.has("unique")).isFalse();
            var plain = json.readTree(frames.get(2).at(text).asText());
            assertThat(plain.at("/unique/artifactId")).isEqualTo(recipe.path("fromArtifactId"));
            assertThat(plain.at("/unique").has("callerTarget")).isFalse();
        } finally {
            service.release();
        }
    }
}
