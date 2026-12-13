package io.effective.retrieval.distribution;

import java.util.ArrayList;
import java.util.List;

/**
 * Feature 368 — the pure gate: {@code evaluate(VmOptionSource, EntryPoint) -> Report}.
 *
 * <p>The entry point is an INPUT, not a rendering concern: FR-008's remedy names where to add the option
 * FOR THAT ENTRY POINT, and the two texts differ. A {@code Report -> lines} renderer could not produce
 * both, and a renderer that CHOSE the remedy would put it outside the structured value — where SC-004's
 * structured arm cannot assert it and "asserted exactly" degrades into a substring check on rendered
 * text.
 *
 * <p>The nested-record shape is a deliberate LOC-budget decision (research D8), not an accident of style.
 */
public final class JvmMemoryGate {

    public static final String FLAG_COMPACT_OBJECT_HEADERS = "UseCompactObjectHeaders";
    public static final String FLAG_STRING_DEDUPLICATION = "UseStringDeduplication";
    public static final String OPTION_MAX_HEAP_SIZE = "MaxHeapSize";
    public static final String OPTION_MAX_RAM_PERCENTAGE = "MaxRAMPercentage";
    public static final String CODE_FLAG_ABSENT = "er.jvm.flag-absent";
    public static final String CODE_HEAP_BELOW_ADVISORY = "er.jvm.heap-below-advisory";
    public static final String CODE_PROBE_UNAVAILABLE = "er.jvm.probe-unavailable";
    /** Strictly less-than. Exactly 4 GiB does NOT warn (data-model §2, SC-004 cell (vi)). */
    public static final long ADVISORY_THRESHOLD_BYTES = 4_294_967_296L;
    private static final String HEAP_OPTION = "-XX:MaxRAMPercentage=50";

    public enum EntryPoint { CLI, SERVE }

    public enum State { PRESENT, ABSENT, UNKNOWN }

    public record Observation(String name, State state, String value, String origin) {
        /** True only when the bean answered and the value meets the requirement, whatever the origin. */
        public boolean satisfied() {
            return state == State.PRESENT && Boolean.parseBoolean(value);
        }
    }

    public record HeapObservation(long maxHeapBytes, String origin, long runtimeMaxMemoryBytes,
            Observation maxRamPercentage) {
        /**
         * Derived from {@code maxHeapBytes} ALONE — neither of the other two fields enters it. A NEGATIVE
         * value means ER could not read {@code MaxHeapSize} at all, and an unread heap is not a
         * proven-deficient one: without the {@code >= 0} guard this record publishes
         * {@code belowAdvisoryThreshold: true} alongside {@code maxHeapBytes: -1} on the probe's own
         * stdout, which is a false claim SC-004's structured arm reads as a real reading.
         */
        public boolean belowAdvisoryThreshold() {
            return maxHeapBytes >= 0 && maxHeapBytes < ADVISORY_THRESHOLD_BYTES;
        }
    }

    public record Diagnostic(String code, String message, String remedy) {
    }

    public record Report(EntryPoint entryPoint, List<Observation> flags, HeapObservation heap,
            List<Diagnostic> diagnostics) {
    }

    private JvmMemoryGate() {
    }

    /** FR-007's parse, pure and separately testable: the gate never calls {@code System.getenv}. */
    public static boolean strictOptIn(String value) {
        return value != null && "strict".equalsIgnoreCase(value.trim());
    }

    public static Report evaluate(VmOptionSource source, EntryPoint entryPoint) {
        List<Observation> flags = List.of(source.get(FLAG_COMPACT_OBJECT_HEADERS),
                source.get(FLAG_STRING_DEDUPLICATION));
        Observation heapSize = source.get(OPTION_MAX_HEAP_SIZE);
        Observation percentage = source.get(OPTION_MAX_RAM_PERCENTAGE);
        HeapObservation heap = new HeapObservation(parseBytes(heapSize), heapSize.origin(),
                source.runtimeMaxMemoryBytes(), percentage);

        List<Diagnostic> diagnostics = new ArrayList<>();
        List<String> unreadable = new ArrayList<>();
        for (Observation flag : flags) {
            if (flag.state() == State.UNKNOWN) {
                unreadable.add(flag.name());
            } else if (flag.state() == State.PRESENT && !flag.satisfied()) {
                diagnostics.add(new Diagnostic(CODE_FLAG_ABSENT,
                        flag.name() + " is available on this JVM and is not enabled",
                        remedy(entryPoint, "-XX:+" + flag.name())));
            }
        }
        // UNKNOWN, ABSENT and a PRESENT value that is not a long all mean ONE thing — ER could not READ
        // the heap — and parseBytes returns -1 for all three. Keying this branch on UNKNOWN alone sent
        // the other two into the advisory below, where they reported "maximum heap is -1 bytes, below the
        // 4294967296-byte advisory threshold": a proven 3.99 GiB deficit ER never measured, and, because
        // LaunchDispatch.failsUnderOptIn keys on that code, a permanent exit 3 for every
        // ER_JVM_GATE=strict CLI launch on such a JVM, whatever the machine's RAM. G7 is absolute: an
        // option ER could not read never fails the opt-in.
        if (heap.maxHeapBytes() < 0) {
            unreadable.add(OPTION_MAX_HEAP_SIZE);
        } else if (heap.belowAdvisoryThreshold()) {
            diagnostics.add(new Diagnostic(CODE_HEAP_BELOW_ADVISORY,
                    "maximum heap is " + heap.maxHeapBytes() + " bytes, below the "
                            + ADVISORY_THRESHOLD_BYTES + "-byte advisory threshold",
                    remedy(entryPoint, HEAP_OPTION)));
        }
        // FR-021.3: at most ONE line, however many observations are unknown, and it recommends NOTHING —
        // ER has proven nothing missing. MaxRAMPercentage is never listed: it is recorded, never counted.
        if (!unreadable.isEmpty()) {
            diagnostics.add(new Diagnostic(CODE_PROBE_UNAVAILABLE,
                    "could not read JVM options: " + String.join(", ", unreadable), ""));
        }
        return new Report(entryPoint, flags, heap, List.copyOf(diagnostics));
    }

    private static long parseBytes(Observation observation) {
        try {
            return observation.state() == State.PRESENT ? Long.parseLong(observation.value().trim()) : -1L;
        } catch (RuntimeException notANumber) {
            return -1L;
        }
    }

    private static String remedy(EntryPoint entryPoint, String option) {
        return entryPoint == EntryPoint.CLI
                ? "add " + option + " to JAVA_OPTS, or launch through ./index.sh"
                : "add \"" + option + "\" to the MCP client config's args, or set JAVA_TOOL_OPTIONS";
    }
}
