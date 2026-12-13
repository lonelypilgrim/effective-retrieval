package com.example.gt;

/**
 * The WRONG-BUT-PLAUSIBLE COMPETITOR for GENERIC_TYPE_ARGUMENT_RECEIVER (research.md D1).
 *
 * <p>Declares {@code label()} with the identical simple name and signature as {@link RedLabel}, and is
 * never called. Its only purpose is to ensure a name-only resolver has somewhere WRONG to land: without
 * it, a resolver that ignores the type argument entirely would still hit the ideal target — because it
 * would be the only candidate — and Axis A would false-green on exactly the shape a binder would fix.
 *
 * <p>{@code AnswerKeyCompetitorTest} asserts this type is indexed. Do not delete it as "unused".
 */
public class BlueLabel {

    public String label() {
        return "blue";
    }
}
