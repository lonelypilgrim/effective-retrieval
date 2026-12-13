package io.effective.retrieval.core.runtime.output;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedMethod;
import jdk.jfr.consumer.RecordingFile;

/**
 * Feature 453 (SVC-03): JFR {@code jdk.MethodTrace} over a set of {@code Class::method} filters, restricted to
 * the calling thread. A filter names every overload of a method, and overloads delegate to one another (for
 * example {@code RelatedContextPacker.pack(full, max)} calls {@code pack(full, max, finalize)}), so every
 * count here is of OUTERMOST invocations: an event nested inside another event of the same key is that
 * invocation's own delegation, not a second call. Nesting is by time window on the one traced thread, as in
 * feature 450's harness. Shared with {@code retrieval-mcp} through this module's test-jar.
 */
public final class MethodTrace {

    private MethodTrace() {
    }

    /** One traced invocation: {@code key} is {@code SimpleClass::method}; times are epoch nanoseconds. */
    public record Call(String key, long start, long end) {
        long nanos() {
            return end - start;
        }

        boolean within(Call outer) {
            return outer.start <= start && end <= outer.end;
        }
    }

    /** Every traced invocation of {@code runs} back-to-back actions, plus their wall time in the recording. */
    public record Result(List<Call> calls, long wallNanos, int runs) {

        /** Invocations of {@code key} not nested inside another invocation of {@code key}. */
        public List<Call> outermost(String key) {
            List<Call> sorted = calls.stream().filter(c -> c.key.equals(key))
                    .sorted(Comparator.comparingLong(Call::start).thenComparing(Comparator.comparingLong(Call::end).reversed()))
                    .toList();
            // One thread: invocations are properly nested or disjoint, so after sorting by start (longest first)
            // a call is a delegation exactly when it lies inside the latest outermost one.
            List<Call> out = new ArrayList<>();
            for (Call call : sorted) {
                if (out.isEmpty() || !call.within(out.getLast())) {
                    out.add(call);
                }
            }
            return out;
        }

        public long count(String key) {
            return outermost(key).size();
        }

        public long nanos(String key) {
            return outermost(key).stream().mapToLong(Call::nanos).sum();
        }

        /** Outermost {@code inner} invocations lying inside some outermost {@code outer} invocation. */
        public List<Call> nested(String outer, String inner) {
            List<Call> outers = outermost(outer);
            return outermost(inner).stream().filter(c -> outers.stream().anyMatch(c::within)).toList();
        }

        public long nestedCount(String outer, String inner) {
            return nested(outer, inner).size();
        }

        public long nestedNanos(String outer, String inner) {
            return nested(outer, inner).stream().mapToLong(Call::nanos).sum();
        }
    }

    @FunctionalInterface
    public interface Action {
        void run() throws Exception;
    }

    /** Traces {@code filters} (each {@code fully.qualified.Class::method}) over {@code runs} runs of the action. */
    public static Result trace(Path scratch, List<String> filters, int runs, Action action) throws Exception {
        long self = Thread.currentThread().threadId();
        Path dump = Files.createTempFile(scratch, "method", ".jfr");
        long wallNanos;
        List<RecordedEvent> events;
        try {
            try (Recording recording = new Recording()) {
                recording.enable("jdk.MethodTrace").with("filter", String.join(";", filters))
                        .withoutStackTrace().withoutThreshold();
                recording.start();
                long t0 = System.nanoTime();
                for (int i = 0; i < runs; i++) {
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
        List<Call> calls = new ArrayList<>();
        for (RecordedEvent event : events) {
            if (!event.getEventType().getName().equals("jdk.MethodTrace")
                    || event.getThread() == null || event.getThread().getJavaThreadId() != self) {
                continue;
            }
            RecordedMethod method = event.getValue("method");
            String type = method.getType().getName();
            calls.add(new Call(type.substring(type.lastIndexOf('.') + 1) + "::" + method.getName(),
                    nanos(event.getStartTime()), nanos(event.getEndTime())));
        }
        return new Result(List.copyOf(calls), wallNanos, runs);
    }

    private static long nanos(Instant instant) {
        return instant.getEpochSecond() * 1_000_000_000L + instant.getNano();
    }
}
