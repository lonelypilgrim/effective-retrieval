package io.effective.retrieval.cli;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.api.testing.Sequential;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

@Sequential // mutates user.dir
class JavaRetrievalCliWiredIndexingTest {
    @TempDir
    Path projectRoot;

    @Test
    void indexCommandUsesRuntimeFactoryAndPersistsGraphManifestAndStatusFields() throws Exception {
        write(projectRoot.resolve("pom.xml"), pom("orders"));
        write(projectRoot.resolve("orders/pom.xml"), pom());
        write(projectRoot.resolve("orders/src/main/java/OrderService.java"), "class OrderService {}");
        RetrievalCliFacade facade = RetrievalCliFacade.withRuntimeFactory(
                RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin())));

        // 126: use --format plain for text rendering with generation IDs
        Invocation invocation = invoke(facade, "index", projectRoot.toString(), "--format", "plain");

        assertThat(invocation.exitCode()).isZero();
        assertThat(invocation.stderr()).isEmpty();
        assertThat(invocation.stdout())
                .contains("artifactGenerationId=generation-")
                .contains("graphGenerationId=generation-")
                .contains("freshness=FRESH")
                // Feature 157 (FR-010): a first index has no fact cache → the named
                // index.incremental_fallback INFO is added (reason=no_cache), so the count is 3.
                .contains("diagnostics=3");
        IndexingManifest manifest = new IndexingManifestStore()
                .load(IndexingCoordinator.manifestPath(projectRoot))
                .orElseThrow();
        assertThat(manifest.kindCounts()).containsExactlyInAnyOrderEntriesOf(Map.of("java.class", 1));
        assertThat(new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(projectRoot)).artifacts())
                .extracting(Artifact::id)
                .containsExactly("java.class:orders.OrderService");

        // 126: use --format plain for the status text rendering
        Invocation status = invoke(facade, "status", "--format", "plain");

        assertThat(status.exitCode()).isZero();
        assertThat(status.stdout()).contains("freshness=FRESH");
    }

    @Test
    void readCommandsLoadPersistedIndexInAFreshFacadeFromProjectRoot() throws Exception {
        write(projectRoot.resolve("pom.xml"), pom("orders"));
        write(projectRoot.resolve("orders/pom.xml"), pom());
        write(projectRoot.resolve("orders/src/main/java/OrderService.java"), "class OrderService {}");
        // Process A: index the project, persisting the workspace under <root>/.effective-retrieval.
        RetrievalCliFacade indexer = RetrievalCliFacade.withRuntimeFactory(
                RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin())));
        assertThat(invoke(indexer, "index", projectRoot.toString()).exitCode()).isZero();

        // Process B: a brand-new facade with no in-memory index must lazily load the persisted
        // index from the working directory (resolved via the user.dir system property).
        RetrievalCliFacade reader = RetrievalCliFacade.withRuntimeFactory(
                RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin())));
        String previousUserDir = System.getProperty("user.dir");
        System.setProperty("user.dir", projectRoot.toString());
        try {
            // 126: use --format plain for text rendering
            Invocation status = invoke(reader, "status", "--format", "plain");
            assertThat(status.exitCode()).isZero();
            assertThat(status.stdout())
                    .contains("freshness=FRESH")
                    .contains("artifactGenerationId=generation-");

            // 126: search default is JSON; check it contains the artifact ID in JSON
            Invocation search = invoke(reader, "search", "OrderService");
            assertThat(search.exitCode()).isZero();
            assertThat(search.stdout()).contains("java.class:orders.OrderService");
        } finally {
            System.setProperty("user.dir", previousUserDir);
        }
    }

    /**
     * Feature 107 US3: the {@code switch-project <root>} command binds the active project and renders the
     * manifest-derived status; a non-indexed root renders a bounded status with index.switch_failed, exit OK.
     */
    @Test
    void switchProjectCommandBindsIndexedRootAndReportsManifestStatus() throws Exception {
        write(projectRoot.resolve("pom.xml"), pom("orders"));
        write(projectRoot.resolve("orders/pom.xml"), pom());
        write(projectRoot.resolve("orders/src/main/java/OrderService.java"), "class OrderService {}");
        RetrievalCliFacade indexer = RetrievalCliFacade.withRuntimeFactory(
                RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin())));
        assertThat(invoke(indexer, "index", projectRoot.toString()).exitCode()).isZero();

        RetrievalCliFacade fresh = RetrievalCliFacade.withRuntimeFactory(
                RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin())));
        // 126: use --format plain for the text rendering with generation IDs
        Invocation switched = invoke(fresh, "switch-project", projectRoot.toString(), "--format", "plain");

        assertThat(switched.exitCode()).isZero();
        assertThat(switched.stderr()).isEmpty();
        assertThat(switched.stdout())
                .contains("freshness=FRESH")
                .contains("artifactGenerationId=generation-")
                .contains("validationSummary=");
        // A subsequent search in the same facade serves the switched project (JSON contains ID).
        Invocation search = invoke(fresh, "search", "OrderService");
        assertThat(search.stdout()).contains("java.class:orders.OrderService");
    }

    @Test
    void switchProjectToNonIndexedRootRendersSwitchFailedAndStaysExitOk(@TempDir Path empty) {
        RetrievalCliFacade fresh = RetrievalCliFacade.withRuntimeFactory(
                RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin())));

        // 126: use --format plain to check the text-based freshness rendering
        Invocation switched = invoke(fresh, "switch-project", empty.toString(), "--format", "plain");

        assertThat(switched.exitCode()).isZero();
        assertThat(switched.stdout()).contains("freshness=NOT_INDEXED");
    }

    @Test
    void switchProjectWithoutArgumentReturnsUsage() {
        RetrievalCliFacade fresh = RetrievalCliFacade.withRuntimeFactory(
                RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin())));

        Invocation switched = invoke(fresh, "switch-project");

        assertThat(switched.exitCode()).isEqualTo(2);
        assertThat(switched.stderr()).contains("project-root");
    }

    private Invocation invoke(RetrievalCliFacade facade, String... args) {
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        int exitCode = JavaRetrievalCli.execute(args, facade,
                new PrintStream(stdout, true, StandardCharsets.UTF_8),
                new PrintStream(stderr, true, StandardCharsets.UTF_8));
        return new Invocation(exitCode, stdout.toString(StandardCharsets.UTF_8), stderr.toString(StandardCharsets.UTF_8));
    }

    private void write(Path path, String content) throws Exception {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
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

    private record Invocation(int exitCode, String stdout, String stderr) {
    }

    private static final class FixturePlugin implements RetrievalPlugin {
        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("fixture", "0.1.0", List.of(), List.of(), List.of("java.class"),
                    List.of(), List.of(), List.of(), List.of(), List.of());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            return List.of((root, context) -> List.of(new Artifact("java.class:orders.OrderService",
                    "java.class", "orders", "OrderService", "orders.OrderService", "OrderService",
                    "OrderService", "orders/src/main/java/OrderService.java:L1-L1", Map.of(), "fixture",
                    "fixture-generation", List.of(new Evidence("fixture",
                    "orders/src/main/java/OrderService.java", 1, 1, "class OrderService", "fixture",
                    Confidence.EXACT)))));
        }
    }
}
