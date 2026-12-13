package io.effective.retrieval.core.runtime.output;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;

/** Counts UTF8 of the served content String, rather than Jackson's differently escaped byte output. */
public final class CompactJsonSizer {
    /** Maximum write chunk of the JDK UTF8 encoder; the first over-budget chunk is counted once. */
    public static final int MAX_BUFFER_BYTES = 8192;

    private CompactJsonSizer() { }

    public static Measurement measure(Object payload, int maxBytes) throws IOException {
        return measure(payload, maxBytes, ResponseJson.mapper());
    }

    /** Genuine serialization/compaction failures propagate so callers can retain their own error policy. */
    public static Measurement measure(Object payload, int maxBytes, ObjectMapper mapper) throws IOException {
        Counter counter = new Counter(maxBytes);
        try (var writer = new OutputStreamWriter(counter, StandardCharsets.UTF_8)) {
            mapper.writeValue(writer, ResponseJson.compact(payload));
        } catch (IOException | RuntimeException ex) {
            // A real primary failure must survive a secondary budget stop suppressed during close.
            if (!budgetCause(ex)) throw ex;
        }
        // Also catches a mapper that swallowed the write exception and returned normally.
        return new Measurement((int) Math.min(Integer.MAX_VALUE, counter.count), counter.exceeded);
    }

    private static boolean budgetCause(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof BudgetExceeded) return true;
        }
        return false;
    }

    /** Bytes are exact when fitting, otherwise capped at Integer.MAX_VALUE after a bounded overshoot. */
    public record Measurement(int bytes, boolean exceededLimit) { }

    private static final class BudgetExceeded extends IOException {
        BudgetExceeded() { super("response size budget exceeded"); }
    }

    private static final class Counter extends OutputStream {
        private final int limit;
        private long count;
        private boolean exceeded;

        Counter(int limit) { this.limit = limit; }

        @Override public void write(int value) throws IOException { add(1); }

        @Override public void write(byte[] value, int offset, int length) throws IOException { add(length); }

        private void add(int length) throws IOException {
            // Throw a fresh sentinel: reusing one would cause self-suppression on automatic close.
            if (exceeded) throw new BudgetExceeded();
            count += length;
            if (count > limit) {
                exceeded = true;
                throw new BudgetExceeded();
            }
        }
    }
}
