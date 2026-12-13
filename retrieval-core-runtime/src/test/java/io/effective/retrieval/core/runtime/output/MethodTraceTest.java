package io.effective.retrieval.core.runtime.output;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;

/**
 * Feature 453: {@link MethodTrace} counts an overload that delegates to another overload as ONE invocation,
 * attributes nested calls to the outermost window, and ignores other threads.
 */
@Isolated("JFR method tracing is JVM-wide")
class MethodTraceTest {

    static final String OUTER = "MethodTraceTest$Fixture::outer";
    static final String INNER = "MethodTraceTest$Fixture::inner";

    @TempDir
    Path dir;

    static final class Fixture {
        static volatile long sink;

        static void outer(int n) throws InterruptedException {
            outer(n, 2); // delegation: one logical outer call
        }

        static void outer(int n, int k) throws InterruptedException {
            for (int i = 0; i < k; i++) {
                inner(n + i);
            }
        }

        static void inner(int n) throws InterruptedException {
            sink += n;
            Thread.sleep(1);
        }
    }

    @Test
    void delegatingOverloadsCountOnceNestedCallsAttributeAndOtherThreadsAreIgnored() throws Exception {
        String type = Fixture.class.getName();
        AtomicBoolean stop = new AtomicBoolean();
        Thread noise = new Thread(() -> {
            while (!stop.get()) {
                try {
                    Fixture.outer(7);
                } catch (InterruptedException e) {
                    return;
                }
            }
        });
        noise.start();
        MethodTrace.Result result;
        try {
            result = MethodTrace.trace(dir, List.of(type + "::outer", type + "::inner"), 3, () -> {
                Fixture.outer(1);
                Fixture.inner(9); // outside every outer window
            });
        } finally {
            stop.set(true);
            noise.join();
        }
        assertThat(result.calls()).filteredOn(c -> c.key().equals(OUTER)).hasSize(6); // both overloads traced
        assertThat(result.count(OUTER)).isEqualTo(3);
        assertThat(result.count(INNER)).isEqualTo(9);
        assertThat(result.nestedCount(OUTER, INNER)).isEqualTo(6);
        assertThat(result.nestedNanos(OUTER, INNER)).isPositive().isLessThanOrEqualTo(result.nanos(OUTER));
        assertThat(result.nanos(OUTER)).isLessThanOrEqualTo(result.wallNanos());
        assertThat(result.runs()).isEqualTo(3);
    }
}
