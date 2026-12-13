package io.effective.retrieval.mcp.madd;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Feature 179 (R2 / FR-011–FR-016) — the in-memory, process-local MADD result cache. Backed by a
 * {@link ConcurrentHashMap} (lock-free reads) with an {@link AtomicLong} aggregate compressed-byte
 * counter; entries are immutable {@link CacheEntry} records published by a single atomic {@code put}
 * (a reader sees a complete entry or {@code null} — never a torn entry, FR-014).
 *
 * <ul>
 *   <li><b>GZIP store</b> (FR-013/FR-016): canonical bytes are GZIP-compressed; decompression
 *       round-trips the original bytes exactly.</li>
 *   <li><b>Sliding TTL</b> (FR-015): each {@code touch} extends expiry to
 *       {@code min(now + baseTtl, createdAt + absoluteCap)} via {@code map.replace} CAS; expiry is
 *       EXCLUSIVE — {@code now >= expiry} is expired.</li>
 *   <li><b>Deterministic eviction</b> (FR-014): {@link #evictionOrder(long)} = expired-first
 *       (oldest-first), then live oldest-by-creation, stable handle tie-break; bounds = entry count
 *       and aggregate compressed bytes, each independently triggering eviction.</li>
 * </ul>
 */
public final class McpResultCache {
    private final ConcurrentHashMap<String, CacheEntry> entries = new ConcurrentHashMap<>();
    private final AtomicLong compressedBytes = new AtomicLong(0);
    private final Object evictionLock = new Object();
    private final MaddConfig config;
    private final LongSupplier nowMillis;

    public McpResultCache(MaddConfig config, LongSupplier nowMillis) {
        this.config = config;
        this.nowMillis = nowMillis;
    }

    public McpResultCache(MaddConfig config) {
        this(config, System::currentTimeMillis);
    }

    /** GZIP-compress {@code canonicalBytes}. Exposed for the seam, which compresses once. */
    public static byte[] gzip(byte[] canonicalBytes) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(32, canonicalBytes.length / 4));
        try (GZIPOutputStream gz = new GZIPOutputStream(out)) {
            gz.write(canonicalBytes);
        } catch (IOException ex) {
            throw new UncheckedIOException("GZIP compression failed", ex);
        }
        return out.toByteArray();
    }

    /** GZIP-decompress {@code compressed} back to the original canonical bytes (FR-016). */
    public static byte[] gunzip(byte[] compressed) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(32, compressed.length * 3));
        try (GZIPInputStream gz = new GZIPInputStream(new ByteArrayInputStream(compressed))) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = gz.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
        } catch (IOException ex) {
            throw new UncheckedIOException("GZIP decompression failed", ex);
        }
        return out.toByteArray();
    }

    /**
     * Stores a complete entry. Evicts deterministically BEFORE the put if either bound would be
     * exceeded, then publishes the entry atomically and adds its compressed size to the aggregate
     * counter.
     */
    public void put(CacheEntry entry) {
        synchronized (evictionLock) {
            evictToFit(entry.compressedBytes().length);
            CacheEntry previous = entries.put(entry.handle(), entry);
            if (previous != null) {
                compressedBytes.addAndGet(-(long) previous.compressedBytes().length);
            }
            compressedBytes.addAndGet(entry.compressedBytes().length);
        }
    }

    /** Reads a non-expired entry. Returns empty for unknown OR expired handles. */
    public Optional<CacheEntry> get(String handle) {
        CacheEntry entry = entries.get(handle);
        if (entry == null) {
            return Optional.empty();
        }
        if (isExpired(entry, nowMillis.getAsLong())) {
            return Optional.empty();
        }
        return Optional.of(entry);
    }

    /** Reads an entry WITHOUT the expiry filter (so the read tool can distinguish expired vs not_found). */
    public Optional<CacheEntry> peek(String handle) {
        return Optional.ofNullable(entries.get(handle));
    }

    public boolean isExpired(CacheEntry entry, long now) {
        return now >= entry.expiryMillis();
    }

    /**
     * Sliding-TTL extension on a successful read (FR-015): {@code min(now + baseTtl,
     * createdAt + absoluteCap)} via CAS. Returns the (possibly extended) live entry, or empty if it
     * was concurrently evicted/expired.
     */
    public Optional<CacheEntry> touch(String handle) {
        long now = nowMillis.getAsLong();
        CacheEntry entry = entries.get(handle);
        if (entry == null || isExpired(entry, now)) {
            return Optional.empty();
        }
        long extended = Math.min(now + config.baseTtlMillis(), entry.createdAtMillis() + config.absoluteCapMillis());
        long newExpiry = Math.max(entry.expiryMillis(), extended);
        if (newExpiry == entry.expiryMillis()) {
            return Optional.of(entry);
        }
        CacheEntry updated = entry.withExpiry(newExpiry);
        if (entries.replace(handle, entry, updated)) {
            return Optional.of(updated);
        }
        // Concurrently evicted/replaced; re-read.
        CacheEntry current = entries.get(handle);
        return current == null || isExpired(current, now) ? Optional.empty() : Optional.of(current);
    }

    public long aggregateCompressedBytes() {
        return compressedBytes.get();
    }

    public int size() {
        return entries.size();
    }

    /** Computes the initial expiry for a fresh entry: {@code min(now + baseTtl, now + absoluteCap)}. */
    public long initialExpiry(long createdAt) {
        return createdAt + Math.min(config.baseTtlMillis(), config.absoluteCapMillis());
    }

    public LongSupplier clock() {
        return nowMillis;
    }

    public MaddConfig config() {
        return config;
    }

    /**
     * Deterministic eviction order (FR-014): expired entries first (oldest-by-creation), then live
     * entries (oldest-by-creation), with a stable handle tie-break. Package-private for unit tests.
     */
    List<String> evictionOrder(long now) {
        List<CacheEntry> snapshot = new ArrayList<>(entries.values());
        snapshot.sort(Comparator
                .comparing((CacheEntry e) -> isExpired(e, now) ? 0 : 1)
                .thenComparingLong(CacheEntry::createdAtMillis)
                .thenComparing(CacheEntry::handle));
        List<String> order = new ArrayList<>(snapshot.size());
        for (CacheEntry e : snapshot) {
            order.add(e.handle());
        }
        return order;
    }

    /** Caller must hold {@link #evictionLock}. Evicts until both bounds admit {@code incomingBytes}. */
    private void evictToFit(int incomingBytes) {
        long now = nowMillis.getAsLong();
        // Evict any expired entries first (they are always safe to drop).
        for (Map.Entry<String, CacheEntry> e : entries.entrySet()) {
            if (isExpired(e.getValue(), now)) {
                removeAndAccount(e.getKey());
            }
        }
        boolean overEntries = entries.size() + 1 > config.maxEntries();
        boolean overBytes = compressedBytes.get() + incomingBytes > config.maxCompressedBytes();
        if (!overEntries && !overBytes) {
            return;
        }
        List<String> order = evictionOrder(now);
        for (String handle : order) {
            if (entries.size() + 1 <= config.maxEntries()
                    && compressedBytes.get() + incomingBytes <= config.maxCompressedBytes()) {
                break;
            }
            removeAndAccount(handle);
        }
    }

    private void removeAndAccount(String handle) {
        CacheEntry removed = entries.remove(handle);
        if (removed != null) {
            compressedBytes.addAndGet(-(long) removed.compressedBytes().length);
        }
    }
}
