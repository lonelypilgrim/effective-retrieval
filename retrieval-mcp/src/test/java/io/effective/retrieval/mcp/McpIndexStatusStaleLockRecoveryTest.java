package io.effective.retrieval.mcp;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.AsyncIndexJobState;
import io.effective.retrieval.core.runtime.index.AsyncIndexJobStore;
import io.effective.retrieval.core.runtime.index.AsyncIndexState;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.ManifestFreshnessProbe;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 248 (US1, facade mirror): {@code McpRetrievalFacade.indexStatus(Path)} gives a STALE_LOCK
 * coordinator result the SAME manifest recovery the NOT_INDEXED branch already gets. Mirrors the on-disk
 * fixture setup of {@link IndexStatusFromManifestTest} (a real CLI index produces a FRESH manifest), then
 * persists a STALE_LOCK async-index-job record so the coordinator returns STALE_LOCK. Contract IDs:
 * C8 (recover), C9 (negative no-manifest), C10 (damaged-snapshot backstop), C11 (FR-013 sticky integration
 * through {@code withRuntimeFactory} — guards H-1). Exact assertions per TQ-003.
 */
class McpIndexStatusStaleLockRecoveryTest {
    @TempDir
    Path projectRoot;

    private static final String STALE_GEN = "gen-stale-record";
    private static final String STALE_JOB_ID = "index-job-123e4567-e89b-12d3-a456-426614174099";

    /** C8: STALE_LOCK coordinator result + FRESH on-disk manifest → FRESH, served graph loadable, recovery WARN. */
    @Test
    void staleLockRootWithFreshManifestRecoversToFreshWithRecoveryWarn() throws Exception {
        String manifestGeneration = cliIndex();
        McpRetrievalFacade facade = facadeWithoutProbe();
        persistStaleLock(root());

        RetrievalStatus status = facade.indexStatus(root());

        assertThat(status.freshness()).isEqualTo("FRESH");
        assertThat(status.artifactGenerationId()).isEqualTo(manifestGeneration);
        assertThat(status.graphGenerationId()).isEqualTo(manifestGeneration);
        assertThat(status.diagnostics()).extracting(Diagnostic::code).contains("index.stale_lock_recovered");
        Diagnostic recovery = status.diagnostics().stream()
                .filter(d -> "index.stale_lock_recovered".equals(d.code())).findFirst().orElseThrow();
        assertThat(recovery.severity()).isEqualTo(io.effective.retrieval.core.api.model.DiagnosticSeverity.WARN);
        assertThat(recovery.generationId()).isEqualTo(manifestGeneration);
        // The served graph is non-empty/loadable (the recovered snapshot is actually servable).
        assertThat(facade.indexStatus(root()).validationSummary()).isNotNull();
    }

    /** C9 (negative): STALE_LOCK root with NO manifest → STALE, index.stale_lock present, recovery WARN absent. */
    @Test
    void staleLockRootWithoutManifestStaysStale() throws Exception {
        writeSource();
        McpRetrievalFacade facade = facadeWithoutProbe();
        persistStaleLock(root());

        RetrievalStatus status = facade.indexStatus(root());

        assertThat(status.freshness()).isEqualTo("STALE");
        assertThat(status.diagnostics()).extracting(Diagnostic::code).contains("index.stale_lock");
        assertThat(status.diagnostics()).extracting(Diagnostic::code).doesNotContain("index.stale_lock_recovered");
    }

    /** C10 (FR-014 backstop): STALE_LOCK + FRESH manifest but DAMAGED snapshot → NOT FRESH (loadStoredIndex backstop). */
    @Test
    void staleLockRootWithDamagedSnapshotDoesNotReportFresh() throws Exception {
        cliIndex();
        // The manifest stays FRESH+fingerprint-COMPATIBLE, but the graph snapshot the facade actually loads is
        // corrupted — the coordinator probe trusts the manifest fingerprint only; the facade load is the backstop.
        Path graphSnapshot = IndexingCoordinator.graphSnapshotPath(root());
        Files.writeString(graphSnapshot, "{ not valid graph snapshot json ]]]");
        McpRetrievalFacade facade = facadeWithoutProbe();
        persistStaleLock(root());

        RetrievalStatus status = facade.indexStatus(root());

        assertThat(status.freshness()).isNotEqualTo("FRESH");
        assertThat(status.diagnostics()).extracting(Diagnostic::code).doesNotContain("index.stale_lock_recovered");
    }

    /**
     * C11 (FR-013 / H-1): build the coordinator THROUGH the production {@code withRuntimeFactory} wiring (the
     * REAL ManifestFreshnessProbe). Persist a STALE_LOCK + FRESH manifest, drive recovery via the facade, then
     * assert the recovery is STICKY: the persisted async-index-job record becomes REUSED(manifest gen) and a
     * second poll returns it verbatim. A missing {@code withRuntimeFactory} probe rewire (NONE) would leave the
     * persisted record STALE_LOCK and FAIL this test (the false-green guard).
     */
    @Test
    void recoveryThroughProductionWiringIsStickyAndPersistsReused() throws Exception {
        String manifestGeneration = cliIndex();
        // Production wiring: the SINGLE-ARG overload is the real production entrypoint (McpServerMain uses it); its
        // body is the one line that injects the manifest-backed probe. Building through it here means a regression
        // of that line to NONE would leave the persisted record STALE_LOCK and FAIL this test — the false-green guard.
        McpRetrievalFacade facade = McpRetrievalFacade.withRuntimeFactory(
                RetrievalRuntimeFactory.withPlugins(List.of(new CleanPlugin())));
        persistStaleLock(root());

        RetrievalStatus first = facade.indexStatus(root());
        assertThat(first.freshness()).isEqualTo("FRESH");
        assertThat(first.diagnostics()).extracting(Diagnostic::code).contains("index.stale_lock_recovered");

        // STICKY: the coordinator OVERWROTE the persisted record to terminal REUSED(manifest gen) — not STALE_LOCK.
        AsyncIndexJobState persisted = new AsyncIndexJobStore().load(root()).orElseThrow();
        assertThat(persisted.state()).isEqualTo(AsyncIndexState.REUSED);
        assertThat(persisted.artifactGenerationId()).isEqualTo(manifestGeneration);

        // A second poll returns the recovered REUSED verbatim — still FRESH, not flapping back to STALE.
        RetrievalStatus second = facade.indexStatus(root());
        assertThat(second.freshness()).isEqualTo("FRESH");
        assertThat(second.artifactGenerationId()).isEqualTo(manifestGeneration);
    }

    // ---- helpers ----

    private Path root() {
        return projectRoot.toAbsolutePath().normalize();
    }

    private McpRetrievalFacade facadeWithoutProbe() {
        // NONE probe: the coordinator returns STALE_LOCK (does not recover) so the facade-local mirror is
        // exercised (C8/C9/C10). C11 uses the real probe to exercise the production sticky-persist path.
        return McpRetrievalFacade.withRuntimeFactory(
                RetrievalRuntimeFactory.withPlugins(List.of(new CleanPlugin())), ManifestFreshnessProbe.NONE);
    }

    /** Produces a real, complete on-disk index (Lucene + graph snapshot + FRESH manifest) and returns its generation. */
    private String cliIndex() throws Exception {
        writeSource();
        RetrievalService cli = RetrievalRuntimeFactory.withPlugins(List.of(new CleanPlugin())).create(root());
        return cli.indexProject(root()).artifactGenerationId();
    }

    /** Overwrites the async-index-job record with a STALE_LOCK for a DIFFERENT generation than the manifest. */
    private void persistStaleLock(Path root) {
        Instant requestedAt = Instant.parse("2026-05-24T09:00:00Z");
        AsyncIndexJobState staleLock = new AsyncIndexJobState(STALE_JOB_ID, root.toString(),
                AsyncIndexState.STALE_LOCK, requestedAt, requestedAt.plusSeconds(1), requestedAt.plusSeconds(2),
                STALE_GEN, STALE_GEN, null, 0,
                List.of(new Diagnostic("index.stale_lock",
                        io.effective.retrieval.core.api.model.DiagnosticSeverity.WARN,
                        "A previously recorded indexing job is no longer running.", List.of(), null, List.of(),
                        "Poll index_status.", STALE_GEN, "async-indexing-coordinator")),
                null);
        new AsyncIndexJobStore().save(root, staleLock);
    }

    private void writeSource() throws Exception {
        Path file = root().resolve("module-a/src/main/java/SyntheticService.java");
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
