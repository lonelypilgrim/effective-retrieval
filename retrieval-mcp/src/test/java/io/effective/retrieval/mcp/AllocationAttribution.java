package io.effective.retrieval.mcp;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordingFile;

/**
 * Feature 453 (US3, R3): where a served call's sampled allocation goes, by FULL-STACK containment. A sample
 * counts toward a site when that site appears anywhere on its stack, not only as the first project frame. In
 * 453's premise spike the first project frame credited 65.5 % of a search's allocation to the handler lambda,
 * which hides the stored-field decoding underneath {@code probeMatches}.
 *
 * <p>A sample's {@code weight} is the bytes the thread allocated since its PREVIOUS sample, so the first sample
 * inside a recording also carries everything allocated before the recording started (probe: 108 MB against
 * about 20 MB actually allocated meanwhile). That first sample is dropped and its weight reported.
 */
final class AllocationAttribution {

    static final String PROBE = "LuceneArtifactSearch.probeMatches";
    static final String PACK = "RelatedContextPacker.pack";

    private AllocationAttribution() {
    }

    /** True when {@code site} ({@code SimpleClass.method}) is any frame of {@code frames}, at any depth. */
    static boolean contains(List<String> frames, String site) {
        return frames.contains(site);
    }

    /** The first {@code io.effective} frame, or {@code <none>}; for orientation only, never for a rule. */
    static String firstProjectFrame(List<String> frames, List<String> qualified) {
        for (int i = 0; i < qualified.size(); i++) {
            if (qualified.get(i).startsWith("io.effective.")) {
                return frames.get(i);
            }
        }
        return "<none>";
    }

    /** Sampled weights: totals over {@code calls} calls; {@code harness} is weight from the measuring class. */
    record Sampled(long total, Map<String, Long> containing, Map<String, Long> topFirstFrames, long harness,
            long truncated, int maxDepth, long samples, long firstSampleDropped) {
        double share(String site) {
            return total == 0 ? 0 : (double) containing.getOrDefault(site, 0L) / total;
        }
    }

    static Sampled sample(Path scratch, int calls, String harnessClass, List<String> sites,
            ServingVerificationHarness.ThrowingRunnable action) throws Exception {
        long self = Thread.currentThread().threadId();
        Path dump = Files.createTempFile(scratch, "alloc", ".jfr");
        List<RecordedEvent> events;
        try {
            try (Recording recording = new Recording()) {
                recording.enable("jdk.ObjectAllocationSample").with("throttle", "10000/s").withStackTrace();
                recording.start();
                for (int i = 0; i < calls; i++) {
                    action.run();
                }
                recording.stop();
                recording.dump(dump);
            }
            events = RecordingFile.readAllEvents(dump);
        } finally {
            Files.deleteIfExists(dump);
        }
        long total = 0;
        long harness = 0;
        long truncated = 0;
        long samples = 0;
        long firstSampleDropped = -1;
        int maxDepth = 0;
        Map<String, Long> containing = new LinkedHashMap<>();
        sites.forEach(s -> containing.put(s, 0L));
        Map<String, Long> first = new TreeMap<>();
        List<RecordedEvent> mine = events.stream()
                .filter(e -> e.getEventType().getName().equals("jdk.ObjectAllocationSample"))
                .filter(e -> e.getThread() != null && e.getThread().getJavaThreadId() == self)
                .sorted(java.util.Comparator.comparing(RecordedEvent::getStartTime)).toList();
        for (RecordedEvent event : mine) {
            long weight = event.getLong("weight");
            if (firstSampleDropped < 0) {
                firstSampleDropped = weight;
                continue;
            }
            if (event.getStackTrace() == null) {
                continue;
            }
            List<String> frames = new ArrayList<>();
            List<String> qualified = new ArrayList<>();
            for (RecordedFrame frame : event.getStackTrace().getFrames()) {
                String type = frame.getMethod().getType().getName();
                qualified.add(type);
                frames.add(type.substring(type.lastIndexOf('.') + 1) + "." + frame.getMethod().getName());
            }
            String top = firstProjectFrame(frames, qualified);
            if (top.startsWith(harnessClass + ".")) {
                harness += weight;
                continue;
            }
            samples++;
            total += weight;
            maxDepth = Math.max(maxDepth, frames.size());
            if (event.getStackTrace().isTruncated()) {
                truncated += weight;
            }
            for (String site : sites) {
                if (contains(frames, site)) {
                    containing.merge(site, weight, Long::sum);
                }
            }
            first.merge(top, weight, Long::sum);
        }
        Map<String, Long> top10 = new LinkedHashMap<>();
        first.entrySet().stream().sorted(Map.Entry.<String, Long>comparingByValue().reversed()).limit(10)
                .forEach(e -> top10.put(e.getKey(), e.getValue()));
        return new Sampled(total, containing, top10, harness, truncated, maxDepth, samples, Math.max(0, firstSampleDropped));
    }
}
