package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Feature 328 — the shared generation-drift fixture for the co-located drift observers and the
 * {@code load-generation-drift} corpus cell.
 *
 * <p>Mirrors {@code GenerationParityContractTest.mutateGraphGenerationToForcedDrift}
 * ({@code retrieval-tests}, {@code :183-201}). It lives here because the whole point of feature 328
 * is that the <b>owning</b> module must be able to see the drift write-back break: with the write at
 * {@code RetrievalService.java:612} deleted, all 3,842 {@code retrieval-core-runtime} tests passed,
 * because every observer lived downstream.
 *
 * <p><b>The snapshot is gzip-framed on disk</b> (feature 138 — the loader accepts a leading
 * {@code '{'} or the gzip magic {@code 0x1f}). A plain {@code Files.readString} on it throws
 * {@code MalformedInputException: Input length = 1}; the mutation must decompress and recompress.
 */
final class DriftFixture {

    /** The sentinel graph generation. Deliberately NOT a minted id, so {@link Canonical328} leaves it literal. */
    static final String FORCED_GENERATION = "forced-drift";

    private DriftFixture() {
    }

    /**
     * Rewrites the staged graph snapshot's {@code graphGenerationId} to {@link #FORCED_GENERATION},
     * so a subsequent {@code loadStoredIndex} takes the drift arm at
     * {@code RetrievalService.java:610-621}.
     *
     * @throws IllegalStateException if the field was not present — a silent no-op here would freeze a
     *     success envelope under a drift name, which is exactly how feature 326 recorded a
     *     successful walk under the {@code NOT_INDEXED} case name
     */
    static void forceGraphGenerationDrift(Path projectRoot) throws IOException {
        // These fixtures test legacy graph drift diagnostics. The modern receipt path rejects
        // the mixed publication before binding and is exercised by GenerationReadWindowTest.
        Files.deleteIfExists(IndexingCoordinator.workspacePath(projectRoot).resolve("index-publication.json"));
        Path snapshot = IndexingCoordinator.graphSnapshotPath(projectRoot);
        String content;
        try (GZIPInputStream gz = new GZIPInputStream(Files.newInputStream(snapshot))) {
            content = new String(gz.readAllBytes(), StandardCharsets.UTF_8);
        }
        String mutated = content.replaceFirst(
                "\"graphGenerationId\"\\s*:\\s*\"[^\"]+\"",
                "\"graphGenerationId\":\"" + FORCED_GENERATION + "\"");
        if (mutated.equals(content)) {
            throw new IllegalStateException(
                    "could not mutate graphGenerationId in snapshot at " + snapshot
                            + " — the fixture would silently record a non-drifted envelope");
        }
        try (GZIPOutputStream gz = new GZIPOutputStream(Files.newOutputStream(snapshot,
                StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING))) {
            gz.write(mutated.getBytes(StandardCharsets.UTF_8));
        }
    }
}
