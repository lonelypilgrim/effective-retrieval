package io.effective.retrieval.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Stress test verifying that 10 sequential index_status polls on a large (≥300 MB) graph snapshot
 * complete within 2 seconds under -Xmx512m. Excluded from default test runs via @Tag("stress") and
 * the retrieval-mcp/pom.xml Surefire excludedGroups=stress configuration.
 */
@Tag("stress")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class McpIndexStatusStressTest {
    @TempDir
    Path projectRoot;

    private Path snapshotPath;

    @AfterAll
    void cleanupLargeSnapshot() throws Exception {
        if (snapshotPath != null && Files.exists(snapshotPath)) {
            Files.delete(snapshotPath);
        }
    }

    @Test
    void tenIndexStatusPollsOnLargeGraphSnapshotCompleteWithinTwoSeconds() throws Exception {
        writeProject(projectRoot);
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin()));
        McpToolGateway gateway = gatewayWithRuntimeFactory(factory);

        // Bring to SUCCEEDED via index_project
        @SuppressWarnings("unchecked")
        McpEntrypointFixture.StatusMap initial = new McpEntrypointFixture.StatusMap(
                (Map<String, Object>) gateway.invoke("manage_project_index", Map.of("action", "reindex", "projectRoot", projectRoot.toString())));
        String jobId = initial.jobId();
        assertThat(initial.state()).isIn("RUNNING", "REUSED", "SUCCEEDED");

        // Await SUCCEEDED
        McpEntrypointFixture.StatusMap succeeded = null;
        for (int attempt = 0; attempt < 100; attempt++) {
            @SuppressWarnings("unchecked")
            McpEntrypointFixture.StatusMap status = new McpEntrypointFixture.StatusMap(
                    (Map<String, Object>) gateway.invoke("manage_project_index", Map.of("action", "inspect", "projectRoot", projectRoot.toString())));
            if ("SUCCEEDED".equals(status.state())) {
                succeeded = status;
                break;
            }
            Thread.sleep(100);
        }
        assertThat(succeeded).isNotNull();

        // Now write a 300 MB+ graph snapshot (wide-array format, not deep nesting)
        snapshotPath = IndexingCoordinator.graphSnapshotPath(projectRoot);
        writeLargeGraphSnapshot(snapshotPath, succeeded.artifactGenerationId());

        // Run 10 index_status polls against the large snapshot; measure total wall-clock
        long startNanos = System.nanoTime();
        for (int i = 0; i < 10; i++) {
            @SuppressWarnings("unchecked")
            McpEntrypointFixture.StatusMap status = new McpEntrypointFixture.StatusMap(
                    (Map<String, Object>) gateway.invoke("manage_project_index", Map.of("action", "inspect", "projectRoot", projectRoot.toString())));
            // After T033, status() reads only the manifest — the response size must be bounded
            byte[] statusBytes = new ObjectMapper().writeValueAsBytes(status.payload());
            assertThat(statusBytes.length)
                    .as("index_status response must be bounded at <= 262 KB")
                    .isLessThanOrEqualTo(262_144);
        }
        long elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000;

        assertThat(elapsedMillis)
                .as("10 sequential index_status polls must complete within 2 s even with 300 MB snapshot")
                .isLessThan(2_000);
    }

    /**
     * Writes a wide-array JSON graph snapshot whose serialized size is ≥300 MB.
     * Uses top-level forwardAdjacency with 30,000 source nodes × 1,000 target IDs each.
     * This produces ~300 MB of JSON without deep nesting, avoiding StackOverflowError under -Xmx512m.
     */
    private void writeLargeGraphSnapshot(Path path, String generationId) throws Exception {
        // Build a wide forwardAdjacency map: 30,000 sources × 1,000 targets each
        // Each target ID is ~12 bytes; with JSON overhead ~15 bytes per entry
        // 30,000 × 1,000 × 15 bytes ≈ 450 MB serialized
        Map<String, List<String>> adjacency = new LinkedHashMap<>();
        for (int i = 0; i < 30_000; i++) {
            List<String> targets = new ArrayList<>(1_000);
            for (int j = 0; j < 1_000; j++) {
                targets.add("t" + i + "." + j);
            }
            adjacency.put("src" + i, targets);
        }
        Map<String, Object> snapshot = Map.of(
                "schemaVersion", "1",
                "artifactGenerationId", generationId,
                "graphGenerationId", generationId,
                "artifacts", List.of(),
                "links", List.of(),
                "forwardAdjacency", adjacency,
                "reverseAdjacency", Map.of()
        );
        byte[] json = new ObjectMapper().writeValueAsBytes(snapshot);
        assertThat(json.length)
                .as("synthetic graph snapshot must be >= 300 MB to stress the status path")
                .isGreaterThanOrEqualTo(300 * 1024 * 1024);
        Files.write(path, json);
    }

    private McpToolGateway gatewayWithRuntimeFactory(RetrievalRuntimeFactory factory) throws Exception {
        Method method = McpServerMain.class.getDeclaredMethod("gatewayWithRuntimeFactory",
                RetrievalRuntimeFactory.class);
        method.setAccessible(true);
        return (McpToolGateway) method.invoke(null, factory);
    }

    private void writeProject(Path root) throws Exception {
        write(root.resolve("pom.xml"), """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <packaging>pom</packaging>
                  <modules>
                    <module>module-a</module>
                  </modules>
                </project>
                """);
        write(root.resolve("module-a/pom.xml"), """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <packaging>jar</packaging>
                </project>
                """);
        write(root.resolve("module-a/src/main/java/StressService.java"), "class StressService {}");
    }

    private void write(Path path, String content) throws Exception {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
    }

    private static final class FixturePlugin implements RetrievalPlugin {
        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("stress-fixture", "0.1.0", List.of(), List.of(), List.of("java.class"),
                    List.of(), List.of(), List.of(), List.of(), List.of());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            return List.of((root, context) -> List.of(new Artifact("java.class:module-a.StressService",
                    "java.class", "module-a", "StressService", "module-a.StressService", "StressService",
                    "StressService", "module-a/src/main/java/StressService.java:L1-L1", Map.of(),
                    "stress-fixture", "fixture-generation", List.of(new Evidence("stress-fixture",
                    "module-a/src/main/java/StressService.java", 1, 1, "class StressService",
                    "fixture", Confidence.EXACT)))));
        }
    }
}
