package io.effective.retrieval.core.runtime.index;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Feature 495 (FR-001/FR-002/FR-005, plan D1): the manifest read functions' results, memoized on the EXACT file
 * bytes that produced them. A verdict is returned only for bytes {@link Arrays#equals identical} to its own; no
 * size, mtime, file key, generation or epoch takes part, so any rewrite -- a same-length, same-id, same-mtime one
 * or a crafted same-id bundle import -- misses (NEW-02 property 3; spec 451's "no attestation, size or mtime key").
 * The two verdicts (a full bind, a 451 generation stream) are kept apart: one never answers for the other. Failures
 * and absence are never stored. Bounded by entry count and retained bytes, least recently used evicted first.
 */
final class ManifestMemo {

    static final int MAX_ENTRIES = 8;
    static final long MAX_ENTRY_BYTES = 64L << 20;
    static final long MAX_TOTAL_BYTES = 128L << 20;

    /** The JVM-wide memo every {@link IndexingManifestStore} built with the public constructor shares. */
    static final ManifestMemo SHARED = new ManifestMemo(MAX_ENTRIES, MAX_ENTRY_BYTES, MAX_TOTAL_BYTES);

    /** Immutable; {@code bytes} is owned by the memo and never exposed. A verdict is null until it succeeded. */
    private record Entry(byte[] bytes, IndexingManifest manifest, String generationId) {
    }

    private final int maxEntries;
    private final long maxEntryBytes;
    private final long maxTotalBytes;
    private final LinkedHashMap<Path, Entry> entries = new LinkedHashMap<>(16, 0.75f, true);
    private long totalBytes;

    ManifestMemo(int maxEntries, long maxEntryBytes, long maxTotalBytes) {
        this.maxEntries = maxEntries;
        this.maxEntryBytes = maxEntryBytes;
        this.maxTotalBytes = maxTotalBytes;
    }

    /** The memoized bind of exactly {@code bytes} at {@code file}, or null. */
    IndexingManifest manifestFor(Path file, byte[] bytes) {
        Entry e = get(file);
        return e != null && e.manifest() != null && Arrays.equals(e.bytes(), bytes) ? e.manifest() : null;
    }

    /** The memoized generation stream of exactly {@code bytes} at {@code file}, or null. */
    String generationFor(Path file, byte[] bytes) {
        Entry e = get(file);
        return e != null && e.generationId() != null && Arrays.equals(e.bytes(), bytes) ? e.generationId() : null;
    }

    /** Records a successful bind of {@code bytes}; the memo takes ownership of the array. */
    void putManifest(Path file, byte[] bytes, IndexingManifest manifest) {
        put(file, bytes, manifest, null);
    }

    /** Records a successful generation stream of {@code bytes}; the memo takes ownership of the array. */
    void putGeneration(Path file, byte[] bytes, String generationId) {
        put(file, bytes, null, generationId);
    }

    /** Files larger than this are never memoized, and the store never reads them into memory either. */
    long maxEntryBytes() {
        return maxEntryBytes;
    }

    synchronized int size() {
        return entries.size();
    }

    synchronized long retainedBytes() {
        return totalBytes;
    }

    private synchronized Entry get(Path file) {
        return entries.get(key(file));
    }

    private synchronized void put(Path file, byte[] bytes, IndexingManifest manifest, String generationId) {
        Path key = key(file);
        Entry old = entries.get(key);
        if (bytes.length > maxEntryBytes) {
            if (old != null) {
                entries.remove(key);
                totalBytes -= old.bytes().length;
            }
            return;
        }
        Entry next;
        if (old != null && Arrays.equals(old.bytes(), bytes)) {
            // Same bytes: keep the other verdict and the array already retained.
            next = new Entry(old.bytes(), manifest != null ? manifest : old.manifest(),
                    generationId != null ? generationId : old.generationId());
        } else {
            next = new Entry(bytes, manifest, generationId);
            totalBytes += bytes.length - (old == null ? 0 : old.bytes().length);
        }
        entries.put(key, next);
        Iterator<Map.Entry<Path, Entry>> eldest = entries.entrySet().iterator();
        while ((entries.size() > maxEntries || totalBytes > maxTotalBytes) && eldest.hasNext()) {
            Map.Entry<Path, Entry> victim = eldest.next();
            totalBytes -= victim.getValue().bytes().length;
            eldest.remove();
        }
    }

    private static Path key(Path file) {
        return file.toAbsolutePath().normalize();
    }
}
