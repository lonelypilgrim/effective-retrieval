package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.mcp.AgentCatalog;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AgentProjectCliTest {
    @TempDir Path directory;

    @Test void cliAndMcpUseTheSameRootAndPluginIdentities() throws Exception {
        var root = directory.toRealPath();
        var factory = RetrievalRuntimeFactory.localDefault();
        var names = List.of("er_project");
        var env = Map.of("ER_MCP_TOOLS","er_project", "EFFECTIVE_RETRIEVAL_ROOT",root.toString());
        var facade = RetrievalCliFacade.withRuntimeFactory(factory);
        try {
            var client = AgentCatalog.session(env.get("EFFECTIVE_RETRIEVAL_ROOT"),factory,names,facade::switchProject);
            var args = AgentCatalog.arguments(new String[]{"{\"health\":true}"});
            assertThat(args).containsExactlyEntriesOf(Map.of("health", true));
            var page = client.project(args);
            assertThat(page).containsEntry("plugins",factory.pluginVersions());
            assertThat(page).containsEntry("root",root.toString());
            assertThat(page).containsEntry("tools",names);
            assertThat(page).containsEntry("model","unconfigured");
            assertThat(page).containsEntry("freshness","MISSING");
            assertThat(page).containsEntry("health",Map.of("status","unavailable"));
            var buffer = new ByteArrayOutputStream();
            CliJson.writeStrict(new PrintStream(buffer),page);
            var returned = new ObjectMapper().readTree(buffer.toByteArray());
            assertThat(returned.at("/health/status").asText()).isEqualTo("unavailable");
            assertThat(returned.path("generation").isMissingNode()).isTrue();
            assertThat(returned.path("tools").size()).isOne();
            assertThat(returned.at("/tools/0").asText()).isEqualTo("er_project");
            assertThat(root.resolve(".effective-retrieval")).doesNotExist();
        } finally {
            facade.close();
        }
    }

    @ParameterizedTest
    @ValueSource(strings={"true","[]","42","null","{} {}", "{\"health\":true,\"health\":false}", "{", ""})
    void invalidJsonCannotBindTheCurrentWorkingDirectory(String text) {
        var args = new String[]{"agent-project",text};
        var out = new ByteArrayOutputStream();
        var err = new ByteArrayOutputStream();
        var facade = RetrievalCliFacade.withRuntimeFactory(RetrievalRuntimeFactory.withPlugins(List.of()));
        try {
            int code = JavaRetrievalCli.execute(args,facade,new PrintStream(out),new PrintStream(err));
            assertThat(code).isEqualTo(2);
            assertThat(out.size()).isZero();
            assertThat(err.toString().trim()).isEqualTo("Expected one JSON object");
        } finally {
            facade.close();
        }
    }

    @Test void absentArgumentsAndMultipleArgumentsAreDifferent() {
        assertThat(AgentCatalog.arguments(new String[0])).isEmpty();
        var exception = assertThrows(IllegalArgumentException.class,
                () -> AgentCatalog.arguments(new String[]{"{}", "{}"}));
        assertThat(exception.getMessage()).isEqualTo("Expected one JSON object");
    }

    @Test void nestedBaselineRemainsDataInsteadOfBeingInterpretedAsAPath() throws Exception {
        var args = AgentCatalog.arguments(new String[]{
                "{\"health\":true,\"baseline\":{\"root\":\"/tmp\",\"generation\":\"x\",\"config\":\"file\"}}"});
        var factory = RetrievalRuntimeFactory.withPlugins(List.of());
        var root = directory.toRealPath();
        var session = AgentCatalog.session(root.toString(),factory,List.of("er_project"),p -> {
            throw new AssertionError("Malformed baseline cannot trigger a bind");
        });
        var result = session.project(args);
        assertThat(result).isEqualTo(Map.of("error","invalid_request"));
        assertThat(session.root()).isEqualTo(root);
    }

    @Test void allDocumentedConfigExtensionsAreObserved() throws Exception {
        var root = directory.toRealPath();
        Files.writeString(root.resolve("pom.xml"), "<project/>");
        var factory = RetrievalRuntimeFactory.withPlugins(List.of());
        var cli = RetrievalCliFacade.withRuntimeFactory(factory);
        try {
            cli.index(root);
            var agent = AgentCatalog.session(root.toString(),factory,List.of("er_project"),cli::switchProject);
            var baseline = agent.project(Map.of("health",true));
            assertThat(baseline.get("freshness")).isEqualTo("FRESH");
            var observed = ((Map<?,?>) baseline.get("health")).get("observation");
            Map<String,Object> args = Map.of("health",true,"baseline",observed);
            for (String ext : List.of("yml","yaml","xml","gradle","gradle.kts","properties")) {
                Path input = Files.writeString(root.resolve("loaded."+ext), "private value");
                var drift = agent.project(args);
                var health = (Map<?,?>) drift.get("health");
                assertThat(health.get("configChanged")).as(ext).isEqualTo(true);
                assertThat(health.get("status")).as(ext).isEqualTo("current");
                assertThat(health.toString()).doesNotContain("private value");
                Files.delete(input);
                var restored = agent.project(args);
                var current = (Map<?,?>) restored.get("health");
                assertThat(current.get("configChanged")).isEqualTo(false);
                assertThat(current.get("observation")).isEqualTo(observed);
            }
        } finally {
            cli.close();
        }
    }
    @Test void commandDispatchReportsOnlyTheConfiguredAgentMetadata() throws Exception {
        var factory = RetrievalRuntimeFactory.withPlugins(List.of());
        var buffer = new ByteArrayOutputStream();
        var err = new ByteArrayOutputStream();
        try (var facade = RetrievalCliFacade.withRuntimeFactory(factory)) {
            var code = JavaRetrievalCli.execute(new String[]{"agent-project"}, facade,
                    new PrintStream(buffer), new PrintStream(err));
            assertThat(code).isZero();
            assertThat(err.size()).isZero();
        }
        var page = new ObjectMapper().readTree(buffer.toByteArray());
        Path selected = Path.of(System.getenv().getOrDefault("EFFECTIVE_RETRIEVAL_ROOT", "")).toAbsolutePath();
        assertThat(page.path("root").asText()).isEqualTo(selected.toString());
        assertThat(page.at("/tools/0").asText()).isEqualTo("er_project");
        assertThat(page.path("tools").size()).isOne();
        assertThat(page.path("plugins").size()).isZero();
        assertThat(page.has("health")).isFalse();
        assertThat(page.path("model").asText()).isEqualTo("unconfigured");
    }

    @Test void aWellFormedButForbiddenProjectOverrideReturnsAnOperationError() throws Exception {
        var output = new ByteArrayOutputStream();
        var errors = new ByteArrayOutputStream();
        var args = new String[]{"agent-project","{\"projectRoot\":\"/untrusted\"}"};
        try (var facade = RetrievalCliFacade.withRuntimeFactory(RetrievalRuntimeFactory.withPlugins(List.of()))) {
            var code = JavaRetrievalCli.execute(args,facade,new PrintStream(output),new PrintStream(errors));
            assertThat(code).isOne();
            assertThat(errors.size()).isZero();
        }
        var result = new ObjectMapper().readTree(output.toByteArray());
        assertThat(result.path("error").asText()).isEqualTo("invalid_request");
        assertThat(result.size()).isOne();
        assertThat(output.toString()).doesNotContain("/untrusted");
    }
}
