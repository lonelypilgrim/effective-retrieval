package io.effective.retrieval.graph.snapshot;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;

/**
 * Feature 136: a single-entry caching decorator over {@link GraphSnapshotStore} for the WARM MCP server.
 *
 * <p>Every graph/read-model call (impact, explain_flow, trace_path, traverse, get_test_coverage,
 * assemble_fix_context, get_architecture) reloads the on-disk graph snapshot, and
 * {@link GraphSnapshotStore#load(Path)} is a full eager JSON parse (~88 MB / tens of thousands of
 * artifacts+links at OpenMRS scale) — the dominant per-call latency. This decorator parses the snapshot
 * ONCE per generation and returns the cached, already-parsed {@link GraphSnapshot} while the underlying
 * file is unchanged.
 *
 * <p><b>Freshness (the load-bearing invariant):</b> the cache key is the file's
 * (path, lastModifiedTime, size). A re-index rewrites the snapshot via {@code save}'s temp-file +
 * {@code Files.move(ATOMIC_MOVE, REPLACE_EXISTING)}, reliably changing the size (the rewritten
 * {@code generationId} changes the bytes) and the mtime, so the next {@code load} misses and re-parses.
 * {@code save}/{@code build} are inherited UNCHANGED and never populate the cache, so a save followed by a
 * load always re-parses the new file. Caching changes only WHEN we parse, never WHAT we parse.
 *
 * <p>Bounded: at most ONE parsed snapshot is retained. This store assumes one snapshot path per instance
 * (the runtime constructs one per bound project); a load for a different path is a miss and replaces the
 * entry. {@link #load(Path)} is {@code synchronized} — indexing runs on a background thread, so reads can
 * race the writer; the atomic rename guarantees a read sees either the complete old or complete new file,
 * and the next read re-parses the new one.
 */
public final class CachingGraphSnapshotStore extends GraphSnapshotStore {

    // Single-entry cache; assumes one snapshot path per store instance (one bound project).
    private Path cachedFile;
    private FileTime cachedMtime;
    private long cachedSize = -1L;
    private GraphSnapshot cached;

    @Override
    public synchronized GraphSnapshot load(Path file) {
        FileTime mtime;
        long size;
        try {
            mtime = Files.getLastModifiedTime(file);
            size = Files.size(file);
        } catch (IOException ex) {
            // The file is missing/unreadable — never serve a stale snapshot for a vanished file. Clear the
            // cache and delegate so the base store raises the proper GraphSnapshotLoadException.
            invalidate();
            return super.load(file);
        }
        if (cached != null && file.equals(cachedFile) && mtime.equals(cachedMtime) && size == cachedSize
                && peekGenerations(file).filter(ids ->
                        java.util.Objects.equals(ids.artifactGenerationId(), cached.artifactGenerationId())
                        && java.util.Objects.equals(ids.graphGenerationId(), cached.graphGenerationId()))
                        .isPresent()) {
            return cached;
        }
        GraphSnapshot loaded = super.load(file);
        cachedFile = file;
        cachedMtime = mtime;
        cachedSize = size;
        cached = loaded;
        return loaded;
    }

    /**
     * Feature 383 (FR-004): drop the retained snapshot.
     *
     * <p>Was private, and called only on the vanished-file path. It is now the override of
     * {@link GraphSnapshotStore#invalidate()} as well, so an evicted project's parsed snapshot —
     * tens of MB at OpenMRS scale, and the single largest heap item a bound project holds after
     * its artifact list — is released when the bound-project cache drops the service, instead of
     * living until the whole server dies. Same body, two callers.
     *
     * <p>{@code synchronized} for the same reason {@link #load(Path)} is: indexing runs on a
     * background thread and may be inside {@code load} while an eviction runs here.
     */
    @Override
    public synchronized void invalidate() {
        cachedFile = null;
        cachedMtime = null;
        cachedSize = -1L;
        cached = null;
    }
}
