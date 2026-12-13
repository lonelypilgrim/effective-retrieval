package io.effective.retrieval.mcp.trace;

import io.effective.retrieval.core.runtime.output.ResponseJson;

/**
 * The per-session index census, written as ONE line of the trace record (feature 381, FR-001).
 *
 * <p><strong>Why this line exists.</strong> Feature 375 measured that a shape-only record cannot
 * tell a served answer from an empty one: a not-found read records {@code outcome: ok},
 * {@code errorCode: null} and a non-zero {@code resultBytes}, because the diagnostic rides inside
 * the payload the schema deliberately does not record. Every remaining discriminator was a
 * threshold over overlapping ranges. This line answers the question without one — a reader compares
 * two integers instead of guessing at a byte count.
 *
 * <p><strong>Four facts, four encodings, no sentinel.</strong> {@code 0} is never an absence;
 * {@code null} is never a zero; and the fourth fact — <em>no census was taken</em> — is the
 * ABSENCE of this line, which no value in it can imitate. The anti-pattern this is written against
 * ships in this repository: {@code AgentInstructions.artifactCount} returns {@code 0} for
 * <em>unknown</em>.
 *
 * <p><strong>Every nullable field is serialized as an explicit JSON {@code null} key, never
 * omitted.</strong> An omitted key and a recorded absence are different facts — the trace record's
 * existing rule ({@code specs/370-mcp-call-trace/contracts/trace-record.md}), applied unchanged.
 * {@link #toJsonLine()} is the one place that is decided.
 *
 * @param kind          literal {@code "census"} — the third kind, beside {@code "entry"} and
 *                      {@code "diagnostic"}
 * @param atEpochMs     from the recorder's injected clock
 * @param afterSeq      the last entry {@code seq} written before this line, {@code 0} when none —
 *                      {@link TraceDiagnosticLine}'s idiom, so a reader locates the census in the
 *                      session without assuming a line position
 * @param state         exactly one of {@link #STATE_BOUND}, {@link #STATE_UNBOUND},
 *                      {@link #STATE_UNAVAILABLE}
 * @param generationId  the generation the counts were taken from; explicit {@code null} unless
 *                      {@code state} is {@code "bound"}
 * @param artifactCount artifacts in that generation. Under {@code "bound"}: a non-negative
 *                      MEASUREMENT ({@code 0} means genuinely empty) or an explicit {@code null}
 *                      meaning NOT MEASURABLE. Never a sentinel.
 * @param linkCount     NAVIGABLE links ({@code graphLinkCount}), under the same rule and decided
 *                      independently of {@code artifactCount}
 */
public record TraceCensusLine(
        String kind,
        long atEpochMs,
        int afterSeq,
        String state,
        String generationId,
        Integer artifactCount,
        Integer linkCount
) {
    public static final String KIND = "census";

    public static final String STATE_BOUND = "bound";
    public static final String STATE_UNBOUND = "unbound";
    public static final String STATE_UNAVAILABLE = "unavailable";

    public TraceCensusLine {
        if (!KIND.equals(kind)) {
            throw new IllegalArgumentException("census kind must be " + KIND + ", was " + kind);
        }
        if (!STATE_BOUND.equals(state) && !STATE_UNBOUND.equals(state)
                && !STATE_UNAVAILABLE.equals(state)) {
            throw new IllegalArgumentException("census state must be one of "
                    + STATE_BOUND + "|" + STATE_UNBOUND + "|" + STATE_UNAVAILABLE + ", was " + state);
        }
        if (afterSeq < 0) {
            throw new IllegalArgumentException("census afterSeq must be >= 0, was " + afterSeq);
        }
        if (STATE_BOUND.equals(state)) {
            if (generationId == null || generationId.isBlank()) {
                throw new IllegalArgumentException(
                        "a bound census must name a generation; blank or null is not a generation");
            }
        } else {
            // The whole point of the encoding: a non-bound census carries NO value a reader could
            // mistake for a measurement. Writing 0 here is the AgentInstructions sentinel.
            if (generationId != null || artifactCount != null || linkCount != null) {
                throw new IllegalArgumentException("a " + state
                        + " census must carry an explicit null generationId, artifactCount and "
                        + "linkCount; a value here would be indistinguishable from a measurement");
            }
        }
        if (artifactCount != null && artifactCount < 0) {
            throw new IllegalArgumentException("census artifactCount must be >= 0, was " + artifactCount);
        }
        if (linkCount != null && linkCount < 0) {
            throw new IllegalArgumentException("census linkCount must be >= 0, was " + linkCount);
        }
    }

    /**
     * The ONE serialisation of this line, and part of its contract rather than a detail of the
     * writer: <strong>the three nullable keys must reach the file as explicit {@code null}s.</strong>
     *
     * <p>What could break that, stated accurately rather than plausibly. {@code ResponseJson}'s
     * compacting {@code toJson} is <em>not</em> the hazard: its Rule-1 strip walks {@code Map} and
     * {@code List} nodes only and returns any other object unchanged, so on a record it is
     * byte-identical to {@code toJsonRaw} — measured, not assumed
     * ({@code ResponseJson.stripEmpties}, and this feature's C4 sabotage log, which records that
     * substitution passing). The real hazards are a {@code @JsonInclude(NON_NULL)} on this record
     * or on the mapper, and a writer that hand-builds a map and skips null entries. Both are
     * INVISIBLE to every Java-level assertion — a {@code null} field and an omitted key are the
     * same object in memory — which is why guard C4's oracle reads the raw text.
     */
    public String toJsonLine() {
        return ResponseJson.toJsonRaw(this);
    }
}
