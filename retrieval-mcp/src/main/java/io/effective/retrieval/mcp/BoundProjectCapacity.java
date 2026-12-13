package io.effective.retrieval.mcp;

import java.util.Locale;
import java.util.Optional;

/**
 * Feature 383 (FR-006/FR-007): how many bound projects the MCP server may retain at once.
 *
 * <p><b>The number this replaces was infinity.</b> {@code McpRetrievalFacade} kept one
 * {@code RetrievalService} per project root in a map that was never read for eviction. Benchmark
 * run {@code full-001} recorded <b>41 server deaths across 1,159 binds (3.5%)</b>, and a two-arm
 * experiment ({@code benchmarks/iqloc-bench4bl/reports/ER-DEFECT-bind-cache-oom.md}) attributed
 * every one of them: distinct binds retain roughly <b>1 GB each and release nothing</b>, while
 * repeat binds of the same project cost nothing at all.
 *
 * <p><b>Why the default is derived rather than fixed.</b> The same experiment ran a heap ladder:
 * 4 GB survived 4 distinct camel-scale binds, 8 GB survived 8, 16 GB survived 15 — strictly linear.
 * A constant chosen for one heap is therefore wrong at every other, and no heap setting makes an
 * unbounded cache safe; a larger heap only moves the cliff.
 *
 * <p><b>Why the default is NOT that ladder.</b> Those counts are where the process <em>died</em>.
 * Arm A held four services at 4,339 MB RSS on a 4 GB heap and failed while constructing the fifth,
 * so adopting the ladder as a capacity would hold the server permanently at the point of failure.
 * Retained projects get at most <b>half</b> the heap, leaving the incoming one room to be built:
 *
 * <pre>capacity = clamp(2, floor(maxMemory / 2 GiB), 8)</pre>
 *
 * The {@code 2 GiB} divisor is twice the measured ~1 GB per camel-scale project. At a 4 GB heap
 * this yields <b>2</b>, where the ladder would have yielded 4.
 *
 * <p><b>Two constants here are judgements, not measurements, and are labelled as such.</b> The
 * floor of {@code 2} is chosen for behaviour rather than memory: a capacity of 1 satisfies the
 * bound while destroying the alternation between two projects that the cache exists to make cheap
 * (measured at 286 ms → 4 ms). The ceiling of {@code 8} exists because no evidence was gathered
 * above a 16 GB heap; erring low costs one index re-read, erring high restores the defect.
 *
 * <p><b>Why this is a pure function.</b> Reading the environment and emitting the diagnostic are
 * the caller's job, so the whole capacity table is unit-testable without forking a JVM per heap
 * size, and the rejection is a returned value rather than a side effect a test must intercept.
 */
final class BoundProjectCapacity {

    /** Environment override, matching the existing {@code ER_MCP_TOOL_TIER} naming convention. */
    static final String ENV_VAR = "ER_MCP_BOUND_PROJECT_CAPACITY";

    /** Twice the measured ~1 GB retained per camel-scale project — see the class javadoc. */
    private static final long BYTES_PER_PROJECT = 2L * 1024L * 1024L * 1024L;

    /** A capacity of 1 satisfies FR-001 and destroys US2. Behavioural floor, not a memory one. */
    static final int MIN_CAPACITY = 2;

    /** No evidence exists above a 16 GB heap. A judgement, erring low on purpose. */
    static final int MAX_DERIVED_CAPACITY = 8;

    private BoundProjectCapacity() {
    }

    /**
     * The resolved capacity, plus the reason an override was refused when one was.
     *
     * @param capacity  always at least {@link #MIN_CAPACITY}
     * @param rejection present iff a non-blank override was supplied and refused; carries the
     *                  offending value and the capacity used instead, so an operator who mistyped
     *                  it is told rather than silently served a different bound
     */
    record Resolved(int capacity, Optional<String> rejection) {
    }

    /**
     * Resolve the capacity from an operator override and the heap ceiling.
     *
     * @param override      the raw {@link #ENV_VAR} value. {@code null} or blank means "unset" and
     *                      produces <b>no</b> rejection — a deliberate choice: {@code VAR=} is how
     *                      a shell clears a variable, so an operator who has cleared it has
     *                      configured nothing wrong, and warning would put a spurious line in the
     *                      log of every correctly-configured server
     * @param maxMemoryBytes the heap ceiling the runtime will honour, normally
     *                       {@code Runtime.getRuntime().maxMemory()} — already container-aware
     *                       under {@code UseContainerSupport}, so a cgroup-capped deployment needs
     *                       no separate configuration. Non-positive and absurd values are tolerated
     *                       rather than trusted: an unbounded heap reports {@code Long.MAX_VALUE}.
     */
    static Resolved resolve(String override, long maxMemoryBytes) {
        int derived = derive(maxMemoryBytes);
        if (override == null || override.isBlank()) {
            return new Resolved(derived, Optional.empty());
        }
        String trimmed = override.trim();
        try {
            int parsed = Integer.parseInt(trimmed);
            if (parsed >= MIN_CAPACITY) {
                // Deliberately NOT clamped to MAX_DERIVED_CAPACITY: that ceiling constrains a guess
                // made without knowing the workload. An operator passing a larger number has
                // measured something, and refusing it would be the tool overruling evidence.
                return new Resolved(parsed, Optional.empty());
            }
        } catch (NumberFormatException ignored) {
            // Fall through to the shared rejection below: an unparseable value and a parseable
            // sub-floor value are the same mistake from the operator's point of view, and both must
            // produce a working server rather than a refusal to start.
        }
        return new Resolved(derived, Optional.of(
                String.format(Locale.ROOT,
                        "%s=%s is not a capacity of at least %d; using %d instead",
                        ENV_VAR, trimmed, MIN_CAPACITY, derived)));
    }

    private static int derive(long maxMemoryBytes) {
        if (maxMemoryBytes <= 0) {
            return MIN_CAPACITY;
        }
        long byHeap = maxMemoryBytes / BYTES_PER_PROJECT;
        long clamped = Math.min(MAX_DERIVED_CAPACITY, Math.max(MIN_CAPACITY, byHeap));
        return (int) clamped;
    }

}
