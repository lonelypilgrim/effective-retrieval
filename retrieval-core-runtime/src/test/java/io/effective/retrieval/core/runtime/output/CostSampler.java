package io.effective.retrieval.core.runtime.output;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 453 (FR-002): warm wall time and thread-allocated bytes of one packing call, plus the JFR counts of
 * the sizing methods inside it. Shared by the rider worst-case measurements in this module and, through the
 * test-jar, in {@code retrieval-mcp}.
 */
public final class CostSampler {

    private CostSampler() {
    }

    public record Timing(int warmup, int samples, long[] wall, long[] alloc) {
        public Map<String, Object> wallMicros() {
            return stats(wall);
        }

        public Map<String, Object> allocatedBytes() {
            return stats(alloc);
        }
    }

    /** 10 warm-ups and 20 samples; 2 and 5 when one call exceeds 2 s, so a pathological case still finishes. */
    public static Timing time(MethodTrace.Action action) throws Exception {
        com.sun.management.ThreadMXBean threads = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        if (!threads.isThreadAllocatedMemoryEnabled()) {
            threads.setThreadAllocatedMemoryEnabled(true);
        }
        long t = System.nanoTime();
        action.run();
        boolean slow = System.nanoTime() - t > 2_000_000_000L;
        int warmup = slow ? 2 : 10;
        int samples = slow ? 5 : 20;
        for (int i = 1; i < warmup; i++) {
            action.run();
        }
        long[] wall = new long[samples];
        long[] alloc = new long[samples];
        for (int i = 0; i < samples; i++) {
            long a0 = threads.getCurrentThreadAllocatedBytes();
            long t0 = System.nanoTime();
            action.run();
            wall[i] = (System.nanoTime() - t0) / 1_000;
            alloc[i] = threads.getCurrentThreadAllocatedBytes() - a0;
        }
        return new Timing(warmup, samples, wall, alloc);
    }

    /** Median (upper middle), p95, min and max of a sorted copy. */
    public static Map<String, Object> stats(long[] values) {
        long[] sorted = values.clone();
        Arrays.sort(sorted);
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("median", sorted[sorted.length / 2]);
        s.put("p95", sorted[Math.min(sorted.length - 1, (int) (sorted.length * 0.95))]);
        s.put("min", sorted[0]);
        s.put("max", sorted[sorted.length - 1]);
        return s;
    }

    /** One traced run: the outermost count of each {@code SimpleClass::method} key. */
    public static Map<String, Long> counts(Path scratch, List<String> filters, MethodTrace.Action action)
            throws Exception {
        MethodTrace.Result trace = MethodTrace.trace(scratch, filters, 1, action);
        Map<String, Long> counts = new LinkedHashMap<>();
        for (String filter : filters) {
            String type = filter.substring(0, filter.indexOf("::"));
            String key = type.substring(type.lastIndexOf('.') + 1) + filter.substring(filter.indexOf("::"));
            counts.put(key, trace.count(key));
        }
        return counts;
    }

    public static Map<String, Object> header(String feature) {
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("feature", feature);
        report.put("head", System.getProperty("er.measure.head", "unknown"));
        report.put("jvm", System.getProperty("java.vm.name") + " " + System.getProperty("java.version"));
        report.put("maxHeap", Runtime.getRuntime().maxMemory());
        return report;
    }

    public static void write(Map<String, Object> report, String defaultPath) throws Exception {
        Path out = Path.of(System.getProperty("er.measure.out." + defaultPath, "target/" + defaultPath));
        Files.createDirectories(out.toAbsolutePath().getParent());
        new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT).writeValue(out.toFile(), report);
        System.out.println("453 measurement written to " + out.toAbsolutePath());
    }
}
