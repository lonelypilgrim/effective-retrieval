package io.effective.retrieval.javaparse;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.lang.management.MemoryUsage;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 484, research R12 (FR-005a, FR-005b): the MXBean-backed probe. The summing rules are
 * checked on fake beans, so they hold for any collector; the runtime readings are checked on the test
 * JVM itself.
 */
class RuntimeHeapProbeTest {

    /** A fake pool: only the four methods the probe reads answer. */
    private static MemoryPoolMXBean pool(String name, MemoryType type, boolean usageThreshold, Long used) {
        Map<String, Object> answers = new java.util.HashMap<>();
        answers.put("getName", name);
        answers.put("getType", type);
        answers.put("isUsageThresholdSupported", usageThreshold);
        answers.put("getUsage", used == null ? null : new MemoryUsage(0, used, used, -1));
        return (MemoryPoolMXBean) Proxy.newProxyInstance(MemoryPoolMXBean.class.getClassLoader(),
                new Class<?>[] {MemoryPoolMXBean.class}, (proxy, method, args) -> {
                    if (!answers.containsKey(method.getName())) {
                        throw new UnsupportedOperationException(method.getName());
                    }
                    return answers.get(method.getName());
                });
    }

    private static GarbageCollectorMXBean collector(String name, long count) {
        return (GarbageCollectorMXBean) Proxy.newProxyInstance(GarbageCollectorMXBean.class.getClassLoader(),
                new Class<?>[] {GarbageCollectorMXBean.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> name;
                    case "getCollectionCount" -> count;
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    @Test
    void occupancyCountsOnlyTheHeapPoolsThatSupportUsageThresholds() {
        // G1's layout plus a non-heap pool that supports thresholds and an invalid pool (null usage).
        List<MemoryPoolMXBean> pools = List.of(
                pool("G1 Eden Space", MemoryType.HEAP, false, 1_000L),
                pool("G1 Old Gen", MemoryType.HEAP, true, 100L),
                pool("G1 Survivor Space", MemoryType.HEAP, false, 10_000L),
                pool("Metaspace", MemoryType.NON_HEAP, true, 100_000L),
                pool("Invalid Old Gen", MemoryType.HEAP, true, null),
                pool("Second Old Gen", MemoryType.HEAP, true, 7L));

        assertThat(RuntimeHeapProbe.occupiedHeapBytes(pools)).isEqualTo(107L);
    }

    @Test
    void fullCollectionsSumOnlyTheNamedFullCollectorsAndIgnoreUndefinedCounts() {
        assertThat(RuntimeHeapProbe.fullCollections(List.of(collector("G1 Young Generation", 50),
                collector("G1 Concurrent GC", 8), collector("G1 Old Generation", 3)))).isEqualTo(3L);
        assertThat(RuntimeHeapProbe.fullCollections(List.of(collector("PS Scavenge", 9),
                collector("PS MarkSweep", 2), collector("MarkSweepCompact", -1)))).isEqualTo(2L);
        assertThat(RuntimeHeapProbe.fullCollections(List.of(collector("ZGC Major Cycles", 4),
                collector("ZGC Minor Cycles", 40)))).as("no named collector: valve inactive").isEqualTo(-1L);
        assertThat(RuntimeHeapProbe.fullCollections(List.of(collector("G1 Old Generation", -1))))
                .as("a named collector with an undefined count only").isEqualTo(-1L);
        assertThat(RuntimeHeapProbe.fullCollections(List.of(collector("G1 Old Generation", 0)))).isZero();
    }

    @Test
    void onTheTestJvmTheProbeReadsTheRuntimeHeap() {
        HeapProbe probe = HeapProbe.runtime();
        List<String> collectors = ManagementFactory.getGarbageCollectorMXBeans().stream()
                .map(GarbageCollectorMXBean::getName).toList();
        boolean named = collectors.stream().anyMatch(RuntimeHeapProbe.FULL_COLLECTORS::contains);

        assertThat(probe.maxHeapBytes()).isEqualTo(Runtime.getRuntime().maxMemory());
        assertThat(probe.occupiedHeapBytes()).as("at least one tenured pool holds the loaded classes' data")
                .isPositive();
        if (named) {
            assertThat(probe.fullCollections()).as("collectors %s", collectors).isNotNegative();
        } else {
            assertThat(probe.fullCollections()).as("collectors %s", collectors).isEqualTo(-1L);
        }
    }

    @Test
    void theRuntimeProbesCachedCollectorsAreThePlatformsCollectors() {
        // The probe reads its collector beans once (it is called on every request). The set is fixed
        // for the JVM's life, so its count must equal a fresh read of the platform beans.
        assertThat(HeapProbe.runtime().fullCollections())
                .isEqualTo(RuntimeHeapProbe.fullCollections(ManagementFactory.getGarbageCollectorMXBeans()));
        assertThat(RuntimeHeapProbe.INSTANCE.collectorNames())
                .containsExactlyElementsOf(ManagementFactory.getGarbageCollectorMXBeans().stream()
                        .map(GarbageCollectorMXBean::getName).toList());
    }

    @Test
    void theFixedProbeIsTheOldInjectedHeap() {
        HeapProbe fixed = HeapProbe.fixed(123_456L);

        assertThat(fixed.maxHeapBytes()).isEqualTo(123_456L);
        assertThat(fixed.occupiedHeapBytes()).isZero();
        assertThat(fixed.fullCollections()).as("valve inactive").isEqualTo(-1L);
    }
}
