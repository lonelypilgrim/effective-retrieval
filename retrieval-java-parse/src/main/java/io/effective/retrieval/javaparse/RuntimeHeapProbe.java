package io.effective.retrieval.javaparse;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.lang.management.MemoryUsage;
import java.util.List;
import java.util.Set;

/**
 * Feature 484, research R12: the {@link HeapProbe} backed by the platform MXBeans. Every read is a
 * thread-safe MXBean call; nothing here registers a listener or changes JVM-global state.
 */
final class RuntimeHeapProbe implements HeapProbe {

    static final RuntimeHeapProbe INSTANCE = new RuntimeHeapProbe();

    /**
     * The collectors whose count is a stop-the-world full collection: G1, Parallel and Serial. ZGC's
     * and Shenandoah's major cycles are their normal operation, not a pressure signal, so they are
     * not listed and those collectors leave the valve inactive.
     */
    static final Set<String> FULL_COLLECTORS = Set.of("G1 Old Generation", "PS MarkSweep", "MarkSweepCompact");

    /**
     * Read once: the platform's collector beans are fixed for the JVM's life, and
     * {@link #fullCollections()} runs on every parse request (FR-005b). Rebuilding the list costs about
     * 1.4 µs a call, the cached reads about 0.1 µs (Temurin 25, 2026-11-22).
     */
    private final List<GarbageCollectorMXBean> collectors = List.copyOf(ManagementFactory.getGarbageCollectorMXBeans());

    private RuntimeHeapProbe() {
    }

    /** The names of the collector beans this probe reads, in platform order. */
    List<String> collectorNames() {
        return collectors.stream().map(GarbageCollectorMXBean::getName).toList();
    }

    @Override
    public long maxHeapBytes() {
        return Runtime.getRuntime().maxMemory();
    }

    @Override
    public long occupiedHeapBytes() {
        return occupiedHeapBytes(ManagementFactory.getMemoryPoolMXBeans());
    }

    @Override
    public long fullCollections() {
        return fullCollections(collectors);
    }

    /**
     * FR-005a: the summed current usage of the heap pools that support usage thresholds, which in
     * HotSpot are the tenured pools under every collector. Young pools are left out: between
     * collections they hold mostly garbage. "Usage after the last collection" is not used, because
     * under G1 it stays 0 through young collections. A pool with no usage (invalid) counts 0.
     */
    static long occupiedHeapBytes(List<MemoryPoolMXBean> pools) {
        long occupied = 0;
        for (MemoryPoolMXBean pool : pools) {
            if (pool.getType() == MemoryType.HEAP && pool.isUsageThresholdSupported()) {
                MemoryUsage usage = pool.getUsage();
                if (usage != null) {
                    occupied += usage.getUsed();
                }
            }
        }
        return occupied;
    }

    /** FR-005b: the summed defined counts of {@link #FULL_COLLECTORS}, or {@code -1} if there are none. */
    static long fullCollections(List<GarbageCollectorMXBean> collectors) {
        long total = -1;
        for (GarbageCollectorMXBean collector : collectors) {
            long count = collector.getCollectionCount();
            if (FULL_COLLECTORS.contains(collector.getName()) && count >= 0) {
                total = Math.max(total, 0) + count;
            }
        }
        return total;
    }
}
