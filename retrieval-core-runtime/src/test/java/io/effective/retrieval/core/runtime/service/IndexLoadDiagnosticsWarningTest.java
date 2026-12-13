package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.IndexingValidationSummary;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.SnapshotTestFixtures;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 252 (T010): site 1 — {@link RetrievalService#validationSummary(Path, IndexingManifest,
 * String, long)} corrupt-snapshot path now logs a WARNING with the throwable (FR-001a) while
 * preserving the {@code null} fallback (FR-004, payload-neutral).
 *
 * <p>Fixture (pins THIS catch — REVISE plan-gate Important 4): build a REAL service via the runtime
 * factory + a real index, then OVERWRITE the on-disk {@code graph-snapshot.json} (at
 * {@link IndexingCoordinator#graphSnapshotPath(Path)}) with garbage so that
 * {@code graphSnapshotStore.load(...)} inside {@code validationSummary} throws a {@code RuntimeException}.
 * {@code state == "FRESH"} ensures execution reaches the {@code try} (any other state returns {@code null}
 * before it). The package-private {@code validationSummary} seam is invoked directly from this
 * same-package test (FR-007 — no reflection).
 */
class IndexLoadDiagnosticsWarningTest {

    @TempDir
    Path project;

    @Test
    void validationSummaryCorruptSnapshotLogsWarningAndReturnsNull() throws Exception {
        // Build a real, indexed project so the workspace + snapshot file exist.
        Files.writeString(project.resolve("pom.xml"),
                "<project><modelVersion>4.0.0</modelVersion><groupId>test</groupId>"
                        + "<artifactId>app</artifactId><version>1.0</version></project>");
        RetrievalRuntimeFactory.withPlugins(List.of(new SnapshotTestFixtures.MinimalPlugin()))
                .create(project).indexProject(project);

        // Corrupt the snapshot so graphSnapshotStore.load(...) throws inside validationSummary.
        Path snapshot = IndexingCoordinator.graphSnapshotPath(project);
        assertThat(Files.exists(snapshot)).isTrue();
        Files.write(snapshot, "not-a-valid-graph-snapshot".getBytes(StandardCharsets.UTF_8));

        RetrievalService svc = RetrievalRuntimeFactory
                .withPlugins(List.of(new SnapshotTestFixtures.MinimalPlugin()))
                .create(project);
        IndexingManifest manifest = new IndexingManifest(
                "gen-252", 0, Map.of(), List.of(), List.of(), "2026-06-18T00:00:00Z");

        CopyOnWriteArrayList<LogRecord> records = new CopyOnWriteArrayList<>();
        Logger logger = Logger.getLogger(RetrievalService.class.getName());
        Level prior = logger.getLevel();
        logger.setLevel(Level.ALL);
        Handler handler = new Handler() {
            @Override public void publish(LogRecord r) { records.add(r); }
            @Override public void flush() { }
            @Override public void close() { }
        };
        handler.setLevel(Level.ALL);
        logger.addHandler(handler);

        IndexingValidationSummary summary;
        try {
            summary = svc.validationSummary(project, manifest, "FRESH", 12L);
        } finally {
            logger.removeHandler(handler);
            logger.setLevel(prior);
        }

        // Preserved fallback (FR-004): still returns null.
        assertThat(summary).isNull();

        // Exactly one WARNING record carrying the original throwable + FR-001a content.
        List<LogRecord> warnings = records.stream()
                .filter(r -> r.getLevel() == Level.WARNING)
                .toList();
        assertThat(warnings).hasSize(1);
        LogRecord rec = warnings.get(0);
        assertThat(rec.getThrown()).isInstanceOf(RuntimeException.class);
        assertThat(rec.getMessage())
                .contains("runtime indexing summary")
                .contains("graph-snapshot.json");
    }
}
