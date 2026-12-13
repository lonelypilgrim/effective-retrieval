package io.effective.retrieval.mcp;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordedMethod;
import jdk.jfr.consumer.RecordingFile;

/**
 * Feature 452 (SCH-04): counts and times every Lucene stored-document load a served call makes, attributed to
 * the first project frame on its stack. The filter {@code StoredFields::document} instruments only the two
 * {@code final} overloads ({@code document(int)} and {@code document(int, Set)}); the visitor overload they both
 * delegate to is abstract in {@code StoredFields}, so it has no body to instrument and every load is one event.
 * Attribution is by thread: {@code McpServerMain.serve} handles a frame on its caller.
 */
final class SearchStoredFieldTrace {

    static final String FILTER = "org.apache.lucene.index.StoredFields::document";

    /** The two descriptors a load may legally carry (spec Edge Case 2). */
    static final Set<String> LEGAL_DESCRIPTORS = Set.of("(I)Lorg/apache/lucene/document/Document;",
            "(ILjava/util/Set;)Lorg/apache/lucene/document/Document;");

    private SearchStoredFieldTrace() {
    }

    /** One traced batch of {@code calls} back-to-back runs of {@code action}: totals, not per-call values. */
    record Trace(long loads, Map<String, Long> bySite, Map<String, Long> byDescriptor, long storedNanos,
            long wallNanos, int calls) {
        double perCall(long value) {
            return (double) value / calls;
        }

        double share() {
            return wallNanos == 0 ? 0 : (double) storedNanos / wallNanos;
        }
    }

    static Trace trace(Path scratch, int calls, ServingVerificationHarness.ThrowingRunnable action) throws Exception {
        long self = Thread.currentThread().threadId();
        Path dump = Files.createTempFile(scratch, "stored", ".jfr");
        long wallNanos;
        List<RecordedEvent> events;
        try {
            try (Recording recording = new Recording()) {
                recording.enable("jdk.MethodTrace").with("filter", FILTER).withoutThreshold().withStackTrace();
                recording.start();
                long t0 = System.nanoTime();
                for (int i = 0; i < calls; i++) {
                    action.run();
                }
                wallNanos = System.nanoTime() - t0;
                recording.stop();
                recording.dump(dump);
            }
            events = RecordingFile.readAllEvents(dump);
        } finally {
            Files.deleteIfExists(dump);
        }
        long loads = 0;
        long storedNanos = 0;
        Map<String, Long> bySite = new TreeMap<>();
        Map<String, Long> byDescriptor = new TreeMap<>();
        for (RecordedEvent event : events) {
            if (!event.getEventType().getName().equals("jdk.MethodTrace")
                    || event.getThread() == null || event.getThread().getJavaThreadId() != self) {
                continue;
            }
            RecordedMethod method = event.getValue("method");
            loads++;
            storedNanos += event.getDuration().toNanos();
            byDescriptor.merge(method.getDescriptor(), 1L, Long::sum);
            bySite.merge(site(event), 1L, Long::sum);
        }
        return new Trace(loads, bySite, byDescriptor, storedNanos, wallNanos, calls);
    }

    /** The first {@code io.effective} frame as {@code SimpleClass.method}; no line, so pins survive line shifts. */
    private static String site(RecordedEvent event) {
        if (event.getStackTrace() == null) {
            return "<none>";
        }
        for (RecordedFrame frame : event.getStackTrace().getFrames()) {
            String type = frame.getMethod().getType().getName();
            if (type.startsWith("io.effective.")) {
                return type.substring(type.lastIndexOf('.') + 1) + "." + frame.getMethod().getName();
            }
        }
        return "<none>";
    }
}
