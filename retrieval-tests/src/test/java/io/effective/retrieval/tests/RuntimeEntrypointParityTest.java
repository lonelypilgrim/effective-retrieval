package io.effective.retrieval.tests;

import io.effective.retrieval.cli.JavaRetrievalCli;
import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.index.PluginRunStatus;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.mcp.McpServerMain;
import io.effective.retrieval.mcp.McpToolGateway;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class RuntimeEntrypointParityTest {
    @TempDir
    Path tempDir;

    @Test
    void cliAndMcpIndexEquivalentSyntheticProjectsThroughTheSameRuntimeFactory() throws Exception {
        RuntimeEntrypointFixture cliFixture = syntheticProject(tempDir.resolve("cli-project"));
        RuntimeEntrypointFixture mcpFixture = syntheticProject(tempDir.resolve("mcp-project"));
        RetrievalRuntimeFactory cliFactory = RetrievalRuntimeFactory.withPlugins(List.of(new ParityFixturePlugin()));
        RetrievalRuntimeFactory mcpFactory = RetrievalRuntimeFactory.withPlugins(List.of(new ParityFixturePlugin()));

        CliInvocation cliInvocation = invokeCli(cliFactory, cliFixture.projectRoot());
        Map<String, Object> mcpIndexStatus = invokeMcpAndAwaitTerminal(mcpFactory, mcpFixture.projectRoot());

        Map<String, String> cliFields = statusFields(cliInvocation.stdout());
        assertThat(cliInvocation.exitCode()).isZero();
        assertThat(cliInvocation.stderr()).isEmpty();
        assertThat(cliFields.get("artifactGenerationId")).startsWith("generation-");
        assertThat(cliFields.get("graphGenerationId")).isEqualTo(cliFields.get("artifactGenerationId"));
        assertThat(cliFields.get("artifactGenerationId")).isEqualTo(cliInvocation.status().artifactGenerationId());
        assertThat(cliFields.get("graphGenerationId")).isEqualTo(cliInvocation.status().graphGenerationId());
        assertThat(cliInvocation.status().freshness()).isEqualTo((String) mcpIndexStatus.get("freshness"));
        assertThat(cliFields.get("freshness")).isEqualTo(cliInvocation.status().freshness());
        // MCP diagnosticCount = total diagnostic count (unfiltered); mirrors CLI total
        Object mcpDiagnosticCount = mcpIndexStatus.get("diagnosticCount");
        assertThat(cliFields.get("diagnostics")).isEqualTo(
                String.valueOf(mcpDiagnosticCount instanceof Number n ? n.intValue() : 0));
        assertThat((String) mcpIndexStatus.get("artifactGenerationId")).startsWith("generation-");
        assertThat(mcpIndexStatus.get("graphGenerationId")).isEqualTo(mcpIndexStatus.get("artifactGenerationId"));

        IndexingManifest cliManifest = manifest(cliFixture.projectRoot());
        IndexingManifest mcpManifest = manifest(mcpFixture.projectRoot());
        assertEquivalentManifestShape(cliManifest, mcpManifest);
        assertThat(diagnosticCodes(cliManifest)).containsExactlyElementsOf(diagnosticCodes(mcpManifest));
        assertThat(artifactIds(cliFixture.projectRoot())).containsExactly("java.class:sample.SampleEndpoint");
        assertThat(artifactIds(mcpFixture.projectRoot())).containsExactly("java.class:sample.SampleEndpoint");
    }

    private RuntimeEntrypointFixture syntheticProject(Path projectRoot) throws Exception {
        RuntimeEntrypointFixture fixture = RuntimeEntrypointFixture.at(projectRoot);
        fixture.writeFile("sample-module/pom.xml", pom());
        fixture.writeFile("sample-module/src/main/java/SampleEndpoint.java", "class SampleEndpoint {}");
        fixture.writeFile("pom.xml", pom("sample-module"));
        return fixture;
    }

    private CliInvocation invokeCli(RetrievalRuntimeFactory factory, Path projectRoot) {
        RetrievalCliFacade facade = RetrievalCliFacade.withRuntimeFactory(factory);
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        // 126: use --format plain for the text rendering parsed by statusFields()
        int exitCode = JavaRetrievalCli.execute(
                new String[] {"index", projectRoot.toString(), "--format", "plain"}, facade,
                new PrintStream(stdout, true, StandardCharsets.UTF_8),
                new PrintStream(stderr, true, StandardCharsets.UTF_8));
        return new CliInvocation(exitCode, stdout.toString(StandardCharsets.UTF_8),
                stderr.toString(StandardCharsets.UTF_8), facade.status());
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> invokeMcpAndAwaitTerminal(
            RetrievalRuntimeFactory factory, Path projectRoot) throws Exception {
        McpToolGateway gateway = gatewayWithRuntimeFactory(factory);
        Object result = gateway.invoke("manage_project_index", Map.of("action", "reindex", "projectRoot", projectRoot.toString()));
        assertThat(result).isInstanceOf(Map.class);
        Map<String, Object> indexStatus = (Map<String, Object>) result;
        assertThat(indexStatus.get("state")).isEqualTo("RUNNING");
        assertThat(indexStatus.get("freshness")).isEqualTo("INDEXING");
        for (int attempt = 0; attempt < 50; attempt++) {
            Object status = gateway.invoke("manage_project_index", Map.of("action", "inspect"));
            assertThat(status).isInstanceOf(Map.class);
            Map<String, Object> current = (Map<String, Object>) status;
            if ("SUCCEEDED".equals(current.get("state"))) {
                assertThat(current.get("freshness")).isEqualTo("FRESH");
                assertThat(current.get("jobId")).isEqualTo(indexStatus.get("jobId"));
                return current;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Timed out waiting for MCP async indexing to succeed");
    }

    private McpToolGateway gatewayWithRuntimeFactory(RetrievalRuntimeFactory factory) throws Exception {
        // Feature 177: build the Advanced-tier gateway (this parity test invokes manage_project_index, an
        // Advanced tool not registered in the Core-only default).
        Method method = McpServerMain.class.getDeclaredMethod("gatewayWithRuntimeFactory",
                RetrievalRuntimeFactory.class, boolean.class);
        method.setAccessible(true);
        return (McpToolGateway) method.invoke(null, factory, true);
    }

    private IndexingManifest manifest(Path projectRoot) {
        return new IndexingManifestStore().load(IndexingCoordinator.manifestPath(projectRoot)).orElseThrow();
    }

    private List<String> artifactIds(Path projectRoot) {
        return StreamSupport.stream(new GraphSnapshotStore()
                .load(IndexingCoordinator.graphSnapshotPath(projectRoot))
                .artifacts().spliterator(), false)
                .map(Artifact::id)
                .toList();
    }

    private void assertEquivalentManifestShape(IndexingManifest cliManifest, IndexingManifest mcpManifest) {
        assertThat(cliManifest.artifactCount()).isEqualTo(1);
        assertThat(mcpManifest.artifactCount()).isEqualTo(cliManifest.artifactCount());
        assertThat(mcpManifest.kindCounts()).containsExactlyInAnyOrderEntriesOf(cliManifest.kindCounts());
        assertThat(mcpManifest.rootOriginCounts()).containsExactlyInAnyOrderEntriesOf(cliManifest.rootOriginCounts());
        assertThat(mcpManifest.profileRoots()).containsExactlyInAnyOrderEntriesOf(cliManifest.profileRoots());
        assertThat(cliManifest.pluginStatuses()).singleElement().satisfies(status -> {
            assertThat(status.pluginId()).isEqualTo("parity-fixture");
            assertThat(status.runStatus()).isEqualTo(PluginRunStatus.COMPLETED);
            assertThat(status.artifactCount()).isEqualTo(1);
            assertThat(status.linkCount()).isZero();
        });
        assertThat(mcpManifest.pluginStatuses()).singleElement().satisfies(status -> {
            assertThat(status.pluginId()).isEqualTo("parity-fixture");
            assertThat(status.runStatus()).isEqualTo(PluginRunStatus.COMPLETED);
            assertThat(status.artifactCount()).isEqualTo(1);
            assertThat(status.linkCount()).isZero();
        });
    }

    private Map<String, String> statusFields(String output) {
        return Arrays.stream(output.trim().split(", "))
                .map(part -> part.split("=", 2))
                .collect(Collectors.toMap(part -> part[0], part -> part[1]));
    }

    private List<String> diagnosticCodes(RetrievalStatus status) {
        return status.diagnostics().stream()
                .map(diagnostic -> diagnostic.code())
                .toList();
    }

    private List<String> diagnosticCodes(IndexingManifest manifest) {
        return manifest.diagnostics().stream()
                .map(diagnostic -> diagnostic.code())
                .toList();
    }

    private String pom(String... modules) {
        StringBuilder xml = new StringBuilder("""
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <packaging>pom</packaging>
                  <modules>
                """);
        for (String module : modules) {
            xml.append("    <module>").append(module).append("</module>\n");
        }
        xml.append("""
                  </modules>
                </project>
                """);
        return xml.toString();
    }

    private record CliInvocation(int exitCode, String stdout, String stderr, RetrievalStatus status) {
    }

    private static final class ParityFixturePlugin implements RetrievalPlugin {
        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("parity-fixture", "0.1.0", List.of(), List.of(), List.of("java.class"),
                    List.of(), List.of(), List.of(), List.of(), List.of());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            return List.of((root, context) -> List.of(new Artifact("java.class:sample.SampleEndpoint",
                    "java.class", "sample-module", "SampleEndpoint", "sample.SampleEndpoint", "SampleEndpoint",
                    "SampleEndpoint", "sample-module/src/main/java/SampleEndpoint.java:L1-L1", Map.of(),
                    "parity-fixture", "fixture-generation", List.of(new Evidence("parity-fixture",
                    "sample-module/src/main/java/SampleEndpoint.java", 1, 1, "class SampleEndpoint",
                    "fixture", Confidence.EXACT)))));
        }
    }
}
