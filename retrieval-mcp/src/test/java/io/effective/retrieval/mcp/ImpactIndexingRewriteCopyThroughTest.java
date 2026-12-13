package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.testsupport.AwaitUntil;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 512 (T006, plan gate r1): {@code McpRetrievalFacade.impact} rewrites the reply's diagnostics while an
 * index job runs. Before 512 that rewrite rebuilt the record by constructor and dropped {@code pageInfo},
 * {@code uncertainty} and the kind histogram; a constructor rebuild would also drop {@code originLocation}. Through
 * the copier, every component survives: this test serves {@code impact} over the last completed generation during
 * a forced reindex and checks all four beside {@code index.indexing_in_progress}.
 */
class ImpactIndexingRewriteCopyThroughTest {

    private static final String SERVICE = "java.class:module-a.com.acme.InventoryService";
    private static final String CONTROLLER = "java.class:module-a.com.acme.InventoryController";
    private static final String SERVICE_FILE = "module-a/src/main/java/com/acme/InventoryService.java";

    @TempDir
    Path projectRoot;

    @Test
    @SuppressWarnings("unchecked")
    void everyComponentSurvivesTheIndexingInProgressRewrite() throws Exception {
        BlockingPlugin plugin = new BlockingPlugin();
        writeProject(projectRoot);
        McpToolGateway gateway = McpServerMain.gatewayWithRuntimeFactory(
                RetrievalRuntimeFactory.withPlugins(List.of(plugin)), true);

        McpEntrypointFixture.StatusMap first = index(gateway, false);
        assertThat(plugin.awaitStartedCount(1)).isGreaterThanOrEqualTo(1);
        plugin.release();
        awaitTerminal(gateway, first.jobId());
        Map<String, Object> idle = (Map<String, Object>) gateway.invoke("impact",
                Map.of("artifactId", SERVICE));
        plugin.blockNextRun();

        McpEntrypointFixture.StatusMap reindexing = index(gateway, true);
        assertThat(reindexing.state()).isEqualTo("RUNNING");
        assertThat(plugin.awaitStartedCount(2)).isGreaterThanOrEqualTo(2);
        Map<String, Object> during = (Map<String, Object>) gateway.invoke("impact",
                Map.of("artifactId", SERVICE));
        plugin.release();
        awaitTerminal(gateway, reindexing.jobId());

        assertThat(String.valueOf(during.get("diagnostics"))).contains("index.indexing_in_progress");
        assertThat(String.valueOf(idle.get("diagnostics"))).doesNotContain("index.indexing_in_progress");
        assertThat(during.get("originLocation")).isNotNull().isEqualTo(idle.get("originLocation"));
        assertThat((Map<String, Object>) during.get("originLocation")).containsEntry("path", SERVICE_FILE);
        assertThat(during.get("pageInfo")).isNotNull().isEqualTo(idle.get("pageInfo"));
        assertThat(during.get("uncertainty")).isNotNull().isEqualTo(idle.get("uncertainty"));
        assertThat(during.get("impactedKindHistogram")).isNotNull().isEqualTo(idle.get("impactedKindHistogram"));
        assertThat(during.get("impacted")).isEqualTo(idle.get("impacted"));
    }

    @SuppressWarnings("unchecked")
    private McpEntrypointFixture.StatusMap index(McpToolGateway gateway, boolean force) {
        return new McpEntrypointFixture.StatusMap((Map<String, Object>) gateway.invoke(
                "manage_project_index",
                Map.of("action", "reindex", "projectRoot", projectRoot.toString(), "force", force)));
    }

    private void awaitTerminal(McpToolGateway gateway, String jobId) {
        AwaitUntil.awaitUntil(() -> "SUCCEEDED".equals(inspect(gateway).state()), Duration.ofSeconds(5));
        assertThat(inspect(gateway).jobId()).isEqualTo(jobId);
    }

    @SuppressWarnings("unchecked")
    private McpEntrypointFixture.StatusMap inspect(McpToolGateway gateway) {
        return new McpEntrypointFixture.StatusMap((Map<String, Object>) gateway.invoke(
                "manage_project_index",
                Map.of("action", "inspect", "projectRoot", projectRoot.toString(), "verbose", true)));
    }

    private void writeProject(Path root) throws Exception {
        write(root.resolve("pom.xml"), """
                <project><modelVersion>4.0.0</modelVersion><packaging>pom</packaging>
                  <modules><module>module-a</module></modules></project>
                """);
        write(root.resolve("module-a/pom.xml"), """
                <project><modelVersion>4.0.0</modelVersion><packaging>jar</packaging></project>
                """);
        write(root.resolve(SERVICE_FILE), "package com.acme;\nclass InventoryService {}\n");
        write(root.resolve("module-a/src/main/java/com/acme/InventoryController.java"),
                "package com.acme;\nclass InventoryController {}\n");
    }

    private void write(Path path, String content) throws Exception {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
    }

    private static Artifact artifact(String id, String name, String file, int start, int end) {
        return new Artifact(id, "java.class", "module-a", name, "com.acme." + name, name, name,
                file + ":L" + start + "-L" + end, Map.of(), "blocking-fixture", "fixture-generation",
                List.of(new Evidence("blocking-fixture", file, start, end, "class " + name, "fixture",
                        Confidence.EXACT)));
    }

    private static final class BlockingPlugin implements RetrievalPlugin {
        private final AtomicInteger startedCount = new AtomicInteger();
        private volatile CountDownLatch release = new CountDownLatch(1);

        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("blocking-fixture", "0.1.0", List.of(), List.of(),
                    List.of("java.class"), List.of("calls"), List.of(), List.of(), List.of(), List.of());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            return List.of((root, context) -> {
                startedCount.incrementAndGet();
                try {
                    if (!release.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("synthetic blocking indexer timed out");
                    }
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(ex);
                }
                return List.of(artifact(SERVICE, "InventoryService", SERVICE_FILE, 2, 2),
                        artifact(CONTROLLER, "InventoryController",
                                "module-a/src/main/java/com/acme/InventoryController.java", 2, 2));
            });
        }

        @Override
        public List<LinkExtractor> linkExtractors() {
            return List.of(context -> List.of(new Link(CONTROLLER + "|calls|" + SERVICE, CONTROLLER, SERVICE,
                    "calls", Confidence.EXACT, "fixture", Map.of(), "blocking-fixture", "fixture-generation",
                    List.of(new Evidence("blocking-fixture", "module-a/src/main/java/com/acme/InventoryController.java",
                            2, 2, "calls", "fixture", Confidence.EXACT)))));
        }

        int awaitStartedCount(int expected) {
            AwaitUntil.awaitUntil(() -> startedCount.get() >= expected, Duration.ofSeconds(5));
            return startedCount.get();
        }

        void blockNextRun() {
            release = new CountDownLatch(1);
        }

        void release() {
            release.countDown();
        }
    }
}
