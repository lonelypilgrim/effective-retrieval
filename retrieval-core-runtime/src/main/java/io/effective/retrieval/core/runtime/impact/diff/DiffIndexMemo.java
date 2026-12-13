package io.effective.retrieval.core.runtime.impact.diff;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.index.FileFactCache;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Map;
import java.util.Optional;

/**
 * Feature 531 (T018): the span index and the indexed hashes, kept for as long as their inputs are unchanged, so a
 * diff-seeded call does not rebuild them. The span index is keyed by the snapshot instance; the hashes by the fact
 * cache file's size and modification time (a re-index rewrites the file), and they carry the generation that wrote
 * them so the caller can refuse hashes from another generation than its snapshot's. One entry each; thread-safe by
 * replacing an immutable holder.
 */
public final class DiffIndexMemo {

    private record Spans(GraphSnapshot snapshot, ArtifactSpanIndex index) {
    }

    private record Hashes(Path file, long size, long modified, IndexedFileHashes.Indexed indexed) {
    }

    private volatile Spans spans;
    private volatile Hashes hashes;

    public ArtifactSpanIndex spans(GraphSnapshot snapshot) {
        Spans held = spans;
        if (held != null && held.snapshot() == snapshot) {
            return held.index();
        }
        ArtifactSpanIndex built = ArtifactSpanIndex.build(snapshot);
        spans = new Spans(snapshot, built);
        return built;
    }

    /** As {@link IndexedFileHashes#scan}; a missing or unreadable cache is never held. */
    public Optional<Map<String, String>> hashes(Path workspace) {
        return indexed(workspace).map(IndexedFileHashes.Indexed::hashes);
    }

    /** As {@link IndexedFileHashes#scanWithOwner}; a missing or unreadable cache is never held. */
    public Optional<IndexedFileHashes.Indexed> indexed(Path workspace) {
        Path file = FileFactCache.cachePath(workspace);
        BasicFileAttributes attributes;
        try {
            attributes = Files.readAttributes(file, BasicFileAttributes.class);
        } catch (IOException ex) {
            return Optional.empty();
        }
        long size = attributes.size();
        long modified = attributes.lastModifiedTime().toMillis();
        Hashes held = hashes;
        if (held != null && held.file().equals(file) && held.size() == size && held.modified() == modified) {
            return Optional.of(held.indexed());
        }
        Optional<IndexedFileHashes.Indexed> scanned = IndexedFileHashes.scanWithOwner(workspace);
        scanned.ifPresent(h -> hashes = new Hashes(file, size, modified, h));
        return scanned;
    }
}
