package io.effective.retrieval.mcp.trace;

import java.util.Map;
import java.util.TreeMap;

/**
 * One completed tool call (FR-002).
 *
 * <p>{@code generationId} is the generation the active binding was last SERVED from when the call
 * completed: a verified read that returned, or a standalone successful load (feature 442). It is
 * {@code null} for a bound root that has served nothing. Only while nothing is bound does the generation
 * {@code initialize} observed stand in. No status is read to produce it: a live per-call read would take
 * the cross-process index writer lock and could persist a record, which FR-010 forbids (research D15).
 * So FR-018 slicing now separates generations within a session too, from the first call served from each.
 *
 * @param kind         literal {@code "entry"}, distinguishing this line from an appended diagnostic
 * @param seq          monotonic within the session, origin 1, no gaps
 * @param tool         registered tool name, or {@link #UNREGISTERED_TOOL} when the call named a
 *                     tool that does not exist -- an unregistered name is caller-controlled text
 *                     and is counted, never recorded, exactly like an undeclared parameter key
 * @param outcome      {@code ok} | {@code tool_error} | {@code rejected_before_execute} (FR-006)
 * @param errorCode    present only when {@code outcome != ok}
 * @param shape        declared top-level parameter names and kinds (FR-002a)
 * @param digest       32 lowercase hex chars, 128-bit truncated SHA-256 (FR-002b)
 * @param predicates   per predicate-bearing parameter; {@code null} when the call has none (FR-002c)
 * @param durationMs   wall-clock milliseconds from the injected clock
 * @param resultBytes  serialized size of the canonical result in bytes
 * @param deferred     whether the result was deferred rather than delivered directly
 * @param generationId the generation OBSERVED at this call (see the class note above), or
 *                     {@code null} when nothing has observed one
 */
public record TraceEntry(
        String kind,
        int seq,
        String tool,
        String outcome,
        String errorCode,
        ArgumentShape shape,
        String digest,
        Map<String, PredicateSet> predicates,
        long durationMs,
        long resultBytes,
        boolean deferred,
        String generationId
) {
    public static final String KIND = "entry";

    public static final String OUTCOME_OK = "ok";
    public static final String OUTCOME_TOOL_ERROR = "tool_error";
    public static final String OUTCOME_REJECTED = "rejected_before_execute";

    /**
     * Stand-in for a tool name that is not registered. The real name never reaches the record: it
     * is arbitrary caller text that could be a path, an identifier, or megabytes of anything, and
     * it is the ONE field on an entry that would otherwise be unbounded.
     */
    public static final String UNREGISTERED_TOOL = "<unregistered>";

    public TraceEntry {
        // unmodifiableMap over a TreeMap, NOT Map.copyOf: copyOf's iteration order is unspecified
        // and salt-randomised per JVM, so it would discard the sort and make the serialized key
        // order of a record non-deterministic across runs.
        predicates = predicates == null || predicates.isEmpty()
                ? null
                : java.util.Collections.unmodifiableMap(new TreeMap<>(predicates));
    }
}
