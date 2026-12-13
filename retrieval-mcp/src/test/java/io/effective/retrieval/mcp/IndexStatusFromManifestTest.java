package io.effective.retrieval.mcp;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.IndexingValidationSummary;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.index.PluginRunStatus;
import io.effective.retrieval.core.runtime.index.PluginStatus;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 107 US2 (T013/T014/T015): {@code index_status} derives its ENTIRE payload from the active on-disk
 * manifest. A stale async-job state (a different generation, with a MyBatis warning) must NOT contaminate
 * the reported generation/freshness/diagnostics/validation summary.
 */
class IndexStatusFromManifestTest {
    @TempDir
    Path projectRoot;

    private static final String MYBATIS_CODE = "mybatis.dynamic_sql_unresolved";

    /** T013 / SC-003: a stale async G1+MyBatis-warn is hidden; status reports the clean manifest G2. */
    @Test
    void statusReportsManifestGenerationAndDiagnosticsNotStaleAsyncState() throws Exception {
        writeSource(projectRoot);
        // In-session index with a plugin that EMITS a MyBatis warning → async-job state holds G1 + warning.
        McpRetrievalFacade facade = freshFacade(new WarningPlugin());
        facade.indexProject(projectRoot);
        String asyncGeneration = awaitBound(facade);
        assertThat(facade.indexStatus().diagnostics()).extracting(Diagnostic::code).contains(MYBATIS_CODE);

        // Out-of-band CLI reindex with a CLEAN plugin → on-disk manifest is rewritten to G2 (no warning).
        RetrievalService cli = RetrievalRuntimeFactory.withPlugins(List.of(new CleanPlugin()))
                .create(projectRoot.toAbsolutePath().normalize());
        String manifestGeneration = cli.indexProject(projectRoot.toAbsolutePath().normalize())
                .artifactGenerationId();
        assertThat(manifestGeneration).isNotEqualTo(asyncGeneration);

        RetrievalStatus status = facade.indexStatus();

        assertThat(status.artifactGenerationId()).isEqualTo(manifestGeneration);
        assertThat(status.graphGenerationId()).isEqualTo(manifestGeneration);
        assertThat(status.freshness()).isEqualTo("FRESH");
        // The stale MyBatis warning is ABSENT from the manifest-derived diagnostics.
        assertThat(status.diagnostics()).extracting(Diagnostic::code).doesNotContain(MYBATIS_CODE);
        // The 104 mismatch WARN still fires (async G1 differs from active on-disk G2) — augments, not replaces.
        assertThat(status.diagnostics()).extracting(Diagnostic::code)
                .contains(IndexDiagnosticCodes.GENERATION_MISMATCH);
        // The validation summary counts come from the manifest (G2 generation, clean producer).
        IndexingValidationSummary summary = status.validationSummary();
        assertThat(summary).isNotNull();
        assertThat(summary.generationId()).isEqualTo(manifestGeneration);
        assertThat(summary.artifactGenerationId()).isEqualTo(manifestGeneration);
        assertThat(summary.graphGenerationId()).isEqualTo(manifestGeneration);
        assertThat(summary.diagnosticCounts()).doesNotContainKey(MYBATIS_CODE);
    }

    /** T014a / FR-005: first index_status with no binding auto-binds to the CLI-indexed project. */
    @Test
    void firstStatusCallAutoBindsToCliIndexedProject() throws Exception {
        writeSource(projectRoot);
        RetrievalService cli = RetrievalRuntimeFactory.withPlugins(List.of(new CleanPlugin()))
                .create(projectRoot.toAbsolutePath().normalize());
        String generation = cli.indexProject(projectRoot.toAbsolutePath().normalize()).artifactGenerationId();

        McpRetrievalFacade facade = freshFacade(new CleanPlugin());
        facade.setAutoBindEnvForTest(projectRoot::toString);

        RetrievalStatus status = facade.indexStatus();

        assertThat(status.freshness()).isEqualTo("FRESH");
        assertThat(status.artifactGenerationId()).isEqualTo(generation);
        assertThat(status.diagnostics()).extracting(Diagnostic::code)
                .doesNotContain("index.not_indexed");
    }

    /** T014b / US2.3: nothing resolves → bounded NOT_INDEXED + exactly index.not_indexed. */
    @Test
    void noResolvableProjectReturnsBoundedNotIndexed() {
        McpRetrievalFacade facade = freshFacade(new CleanPlugin());
        facade.setAutoBindEnvForTest(() -> null);
        facade.setAutoBindCandidatesForTest(List::of);

        RetrievalStatus status = facade.indexStatus();

        assertThat(status.freshness()).isEqualTo("NOT_INDEXED");
        assertThat(status.state()).isEqualTo("NOT_INDEXED");
        assertThat(status.validationSummary()).isNull();
        assertThat(status.diagnostics()).extracting(Diagnostic::code).containsExactly("index.not_indexed");
    }

    /** T014c: an older manifest lacking the new fields → status + index.manifest_summary_unavailable. */
    @Test
    void olderManifestYieldsSummaryUnavailableDiagnosticWithoutThrowing() throws Exception {
        writeSource(projectRoot);
        // First produce a real (complete) on-disk index, then overwrite ONLY the manifest with an older
        // shape that lacks the new persisted summary fields (keeping Lucene+graph so loadStoredIndex FRESH).
        RetrievalService cli = RetrievalRuntimeFactory.withPlugins(List.of(new CleanPlugin()))
                .create(projectRoot.toAbsolutePath().normalize());
        cli.indexProject(projectRoot.toAbsolutePath().normalize());
        Path manifestPath = IndexingCoordinator.manifestPath(projectRoot.toAbsolutePath().normalize());
        IndexingManifestStore store = new IndexingManifestStore();
        IndexingManifest current = store.load(manifestPath).orElseThrow();
        // Rebuild as an "older" manifest: pluginStatuses present, but NO persisted summary fields. Feature 174:
        // preserve the current compatibility fingerprint (carried by the real `current` manifest) so the
        // freshness stays FRESH + summary-unavailable rather than INCOMPATIBLE.
        IndexingManifest older = new IndexingManifest(current.generationId(), current.artifactCount(),
                current.kindCounts(),
                List.of(new PluginStatus("clean-fixture", "0.1.0", PluginRunStatus.COMPLETED,
                        current.artifactCount(), 0, List.of())),
                current.diagnostics(), List.of(), current.completedAt(), Map.of(), Map.of(),
                0, Map.of(), List.of(), 0L, null, Map.of(),
                current.engineIndexSchemaVersion(), current.luceneMajorMinor(), current.producerBuild());
        store.save(manifestPath, older);

        McpRetrievalFacade facade = freshFacade(new CleanPlugin());
        facade.setAutoBindEnvForTest(projectRoot::toString);

        RetrievalStatus status = facade.indexStatus();

        assertThat(status.freshness()).isEqualTo("FRESH");
        assertThat(status.artifactGenerationId()).isEqualTo(current.generationId());
        assertThat(status.diagnostics()).extracting(Diagnostic::code)
                .contains(IndexDiagnosticCodes.MANIFEST_SUMMARY_UNAVAILABLE);
        assertThat(status.validationSummary()).isNotNull();
        assertThat(status.validationSummary().elapsedMillis()).isZero();
    }

    /**
     * T015 / US2 in-progress: while an async job is RUNNING for the bound root, index_status reports the
     * in-progress state (with index.indexing_in_progress) using the manifest's last-completed generation —
     * it does NOT fabricate counts from the partial run, and does not switch to the manifest-derived
     * SUCCEEDED payload until the job completes.
     */
    @Test
    void inProgressJobReportsIndexingStateNotFabricatedCounts() throws Exception {
        writeSource(projectRoot);
        // Pre-seed a completed on-disk index so a "last-completed generation" exists on disk.
        RetrievalService cli = RetrievalRuntimeFactory.withPlugins(List.of(new CleanPlugin()))
                .create(projectRoot.toAbsolutePath().normalize());
        cli.indexProject(projectRoot.toAbsolutePath().normalize());

        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch running = new java.util.concurrent.CountDownLatch(1);
        McpRetrievalFacade facade = freshFacade(new BlockingPlugin(running, release));
        try {
            facade.indexProject(projectRoot);
            assertThat(running.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();

            RetrievalStatus status = facade.indexStatus();

            assertThat(status.freshness()).isEqualTo("INDEXING");
            assertThat(status.diagnostics()).extracting(Diagnostic::code)
                    .contains("index.indexing_in_progress");
            // No fabricated validation summary from the partial run.
            assertThat(status.validationSummary()).isNull();
        } finally {
            // Release the blocking plugin AND wait for the async job to fully drain before the method
            // returns. Otherwise the background indexing thread keeps writing artifacts/Lucene/manifest
            // files into @TempDir projectRoot while JUnit is deleting it, racing teardown into a
            // DirectoryNotEmptyException ("Failed to delete temp directory").
            release.countDown();
            awaitBound(facade);
        }
    }

    // ---- helpers ----

    private McpRetrievalFacade freshFacade(RetrievalPlugin plugin) {
        return McpRetrievalFacade.withRuntimeFactory(RetrievalRuntimeFactory.withPlugins(List.of(plugin)));
    }

    private String awaitBound(McpRetrievalFacade facade) throws Exception {
        for (int attempt = 0; attempt < 50; attempt++) {
            RetrievalStatus status = facade.indexStatus();
            if ("FRESH".equals(status.freshness()) && status.artifactGenerationId() != null) {
                return status.artifactGenerationId();
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Timed out waiting for in-session index to complete");
    }

    private void writeSource(Path root) throws Exception {
        Path file = root.resolve("module-a/src/main/java/SyntheticService.java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "class SyntheticService {}");
    }

    private static Artifact artifact(String producer) {
        return new Artifact("java.class:module-a.SyntheticService", "java.class", "module-a", "SyntheticService",
                "module-a.SyntheticService", "SyntheticService", "SyntheticService",
                "module-a/src/main/java/SyntheticService.java:L1-L1", Map.of(), producer, "fixture-generation",
                List.of(new Evidence(producer, "module-a/src/main/java/SyntheticService.java", 1, 1,
                        "class SyntheticService", "fixture", Confidence.EXACT)));
    }

    /** Emits a MyBatis warning during extraction so the async-job state carries it. */
    private static final class WarningPlugin implements RetrievalPlugin {
        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("warning-fixture", "0.1.0", List.of(), List.of(),
                    List.of("java.class"), List.of(), List.of(), List.of(), List.of(), List.of());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            return List.of((root, context) -> {
                context.emit(new Diagnostic(MYBATIS_CODE, DiagnosticSeverity.WARN,
                        "Unresolved dynamic SQL in mapper.", List.of(), "Mapper.xml", List.of(),
                        "Inspect the dynamic SQL.", "fixture-generation", "warning-fixture"));
                return List.of(artifact("warning-fixture"));
            });
        }
    }

    /** Blocks extraction (holding the async job RUNNING) until released, so in-progress can be observed. */
    private static final class BlockingPlugin implements RetrievalPlugin {
        private final java.util.concurrent.CountDownLatch running;
        private final java.util.concurrent.CountDownLatch release;

        BlockingPlugin(java.util.concurrent.CountDownLatch running, java.util.concurrent.CountDownLatch release) {
            this.running = running;
            this.release = release;
        }

        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("blocking-fixture", "0.1.0", List.of(), List.of(),
                    List.of("java.class"), List.of(), List.of(), List.of(), List.of(), List.of());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            return List.of((root, context) -> {
                running.countDown();
                try {
                    release.await(10, java.util.concurrent.TimeUnit.SECONDS);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
                return List.of(artifact("blocking-fixture"));
            });
        }
    }

    private static final class CleanPlugin implements RetrievalPlugin {
        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("clean-fixture", "0.1.0", List.of(), List.of(),
                    List.of("java.class"), List.of(), List.of(), List.of(), List.of(), List.of());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            return List.of((root, context) -> List.of(artifact("clean-fixture")));
        }
    }
}
