package contract;

import java.util.ArrayList;
import java.util.List;

/**
 * Feature 368: {@code EffectiveRetrievalMain}'s prelude writes an advisory to STDERR — never stdout —
 * when a JVM memory closer is missing or the heap is below the advisory threshold. It is emitted on
 * EVERY launch of the shipped jar that does not already carry the flags, which is what the operator-path
 * contract launches are. Stripping it turns the historical "no stderr noise" invariant into "no OTHER
 * noise besides the gate's advisory", exactly as feature 120 did for the shutdown line.
 *
 * <p>The vocabulary is CLOSED to the gate's three codes ({@code JvmMemoryGate.CODE_*}); any other stderr
 * line survives the strip and still fails the caller's assertions. How MANY advisory lines appear is
 * deliberately not asserted by the callers — it depends on the JDK (JEP 534 defaults one flag on from
 * 27) and on the host's RAM (the ergonomic heap can legitimately fall below 4 GiB) — and it is pinned
 * exactly, per cell, by {@code JvmLaunchMatrixIT} in retrieval-distribution.
 *
 * <p><b>Shared, not copied</b> <i>(final review, Optional)</i>: two operator-path contract tests need
 * this strip and an earlier revision carried it verbatim in both, where the closed vocabulary could drift
 * apart silently — one copy learning a fourth code and the other quietly keeping three.
 */
final class JvmAdvisoryStderr {

    private static final List<String> ADVISORY_LINE_PREFIXES = List.of(
            "er.jvm.flag-absent:", "er.jvm.heap-below-advisory:", "er.jvm.probe-unavailable:");

    private JvmAdvisoryStderr() {
    }

    /** Returns {@code stderr} with the gate's advisory lines removed and every other line intact. */
    static String strip(String stderr) {
        // -1: KEEP the trailing empty element, so a stripped stream still ends in its line separator and
        // an exact-equality assertion on a single expected line is unchanged rather than quietly relaxed
        // to "same text, no trailing newline".
        List<String> remainder = new ArrayList<>();
        for (String line : stderr.split("\\R", -1)) {
            if (ADVISORY_LINE_PREFIXES.stream().anyMatch(line::startsWith)) {
                continue;
            }
            remainder.add(line);
        }
        return String.join(System.lineSeparator(), remainder);
    }
}
