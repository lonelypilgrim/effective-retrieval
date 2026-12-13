package io.effective.retrieval.mcp.index;

import io.effective.retrieval.core.runtime.index.AsyncIndexingCoordinator;
import io.effective.retrieval.core.runtime.index.GenerationPublication;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Feature 532 (T010): fault children started through the launcher's main-class seam. Each takes the real child's
 * arguments ({@code --project-root R --job-id J --result P [--force]}). Test-only: production has no fault switch.
 */
public final class ChildFixtureMains {
    private ChildFixtureMains() {
    }

    static String arg(String[] args, String name) {
        for (int i = 0; i < args.length - 1; i++) {
            if (args[i].equals(name)) {
                return args[i + 1];
            }
        }
        throw new IllegalArgumentException("missing " + name);
    }

    /** Allocates until the heap is gone; {@code -XX:+ExitOnOutOfMemoryError} then ends the JVM with status 3. */
    public static final class OomMain {
        public static void main(String[] args) {
            List<long[]> hoard = new ArrayList<>();
            while (true) {
                hoard.add(new long[1 << 16]);
            }
        }
    }

    public static final class ExitSevenMain {
        public static void main(String[] args) {
            System.out.println("exiting with 7");
            System.exit(7);
        }
    }

    /** Never finishes on its own. */
    public static final class SleepMain {
        public static void main(String[] args) throws InterruptedException {
            System.out.println("sleeping");
            System.out.flush();
            Thread.sleep(Long.MAX_VALUE);
        }
    }

    /** Writes a valid COMPLETED result naming the served generation, then outlives any short budget. */
    public static final class ResultThenHangMain {
        public static void main(String[] args) throws InterruptedException {
            Path root = Path.of(arg(args, "--project-root"));
            String generation = GenerationPublication.inspect(root).generation();
            new IndexChildResult(arg(args, "--job-id"), IndexChildResult.Outcome.COMPLETED, generation, generation,
                    List.of(), null, true).write(Path.of(arg(args, "--result")));
            Thread.sleep(Long.MAX_VALUE);
        }
    }

    public static final class GarbageResultMain {
        public static void main(String[] args) throws Exception {
            Path result = Path.of(arg(args, "--result"));
            Files.createDirectories(result.getParent());
            Files.writeString(result, "{\"schema\":\"er.index-child-result/1\",\"jobId\":");
        }
    }

    /** What the real child writes when {@code indexProjectOwned} throws an unexpected runtime exception. */
    public static final class AttemptFailedMain {
        public static void main(String[] args) {
            new IndexChildResult(arg(args, "--job-id"), IndexChildResult.Outcome.ATTEMPT_FAILED, null, null,
                    List.of(AsyncIndexingCoordinator.jobFailedDiagnostic(new IllegalStateException("fixture"))),
                    null, false).write(Path.of(arg(args, "--result")));
        }
    }

    /** Writes 10 KiB to stdout and to stderr, then exits 7 (T023: the bytes must stay in the child log). */
    public static final class NoisyMain {
        public static void main(String[] args) {
            String line = "x".repeat(1023);
            for (int i = 0; i < 10; i++) {
                System.out.println(line);
                System.err.println(line);
            }
            System.out.flush();
            System.err.flush();
            System.exit(7);
        }
    }

    /**
     * Prints the OOM marker, then {@code FIXTURE_NOISE_BYTES} (environment) bytes of other output, then exits 1:
     * the launcher scans only the log's last 64 KiB for the marker.
     */
    public static final class MarkerThenNoiseMain {
        public static void main(String[] args) {
            System.out.println("Exception in thread \"x\" " + ChildIndexLauncher.OOM_MARKER + ": Java heap space");
            int noise = Integer.parseInt(System.getenv("FIXTURE_NOISE_BYTES"));
            String line = "y".repeat(99);
            for (int written = 0; written < noise; written += line.length() + 1) {
                System.out.println(line);
            }
            System.out.flush();
            System.exit(1);
        }
    }
}
