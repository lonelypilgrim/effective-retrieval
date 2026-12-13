package io.effective.retrieval.mcp.trace;

/**
 * What a census MEANS — the single census classifier (feature 381, FR-013, research D10).
 *
 * <p><strong>The signature is the guarantee.</strong> {@link #classify(String, Integer, Integer)}
 * admits a state and two counts and NOTHING else: no {@code resultBytes}, no {@code durationMs}, no
 * per-entry magnitude of any kind. The row this feature answers refuses a byte threshold in any
 * form, and a refusal a later edit can quietly undo is not a refusal. Here the compiler enforces it
 * — there is no parameter to pass a byte count through.
 *
 * <p><strong>One classifier, called by the guards AND by the product.</strong> {@code
 * McpTraceCommand} renders from this type rather than re-deriving a classification of its own.
 * Without the single call site the no-threshold guarantee would hold in the guard while the CLI
 * classified from a private lambda still closing over a {@code TraceEntry} — true where it is
 * measured and false where it ships.
 *
 * <p><strong>The fourth outcome is not in here.</strong> <em>No census was taken</em> is the
 * ABSENCE of a census line, and it is represented by the reader having nothing to classify — never
 * as a fourth argument and never as a sentinel triple. A function that could return it would be a
 * function that could be handed a fabricated one.
 *
 * @param state    the census line's own discriminant, kept so {@code unbound} and
 *                 {@code unavailable} stay distinct: <em>there is no index</em> and <em>we could
 *                 not find out</em> are different facts
 * @param artifacts what the artifact count says
 * @param relations what the NAVIGABLE link count says, decided independently — this is the axis
 *                  hole H2's partial closure rests on, and the axis an implementer who special-cases
 *                  only {@code artifacts} silently collapses. It is named {@code relations} rather
 *                  than {@code links} because {@code GraphSnapshotInterfaceConsumerAuditTest}
 *                  forbids a no-argument accessor of that name anywhere in production code —
 *                  feature 055 deleted one from {@code GraphSnapshot}, and any surviving call is an
 *                  unmigrated call site. Renaming removes a false positive; an allowlist entry would
 *                  have widened a real guard to accommodate a name this class never needed.
 */
public record CensusReading(String state, Population artifacts, Population relations) {

    /**
     * What one count says. Four members, and the difference between the middle two is the whole
     * feature: {@code MEASURED_EMPTY} is <em>there was nothing to get</em>, a measurement;
     * {@code NOT_MEASURABLE} is <em>we could not count it</em>, an absence. `0` is never an
     * absence and {@code null} is never a zero.
     */
    public enum Population {
        /** A measured count greater than zero: there was something to get. */
        MEASURED_PRESENT,
        /** A measured ZERO: there was genuinely nothing to get. */
        MEASURED_EMPTY,
        /** An explicit {@code null} under {@code bound}: the count is not measurable. */
        NOT_MEASURABLE,
        /** No generation is bound, or no status could be read: there is nothing to count. */
        NOT_APPLICABLE
    }

    /**
     * The classification. A pure function of {@code (state, artifactCount, linkCount)}.
     *
     * <p>Callers with no census line do not call this at all — see the class note.
     */
    public static CensusReading classify(String state, Integer artifactCount, Integer linkCount) {
        boolean bound = TraceCensusLine.STATE_BOUND.equals(state);
        return new CensusReading(state,
                population(bound, artifactCount),
                population(bound, linkCount));
    }

    private static Population population(boolean bound, Integer count) {
        if (!bound) {
            return Population.NOT_APPLICABLE;
        }
        if (count == null) {
            return Population.NOT_MEASURABLE;
        }
        return count > 0 ? Population.MEASURED_PRESENT : Population.MEASURED_EMPTY;
    }

    /** Convenience for a parsed line. Still the same three inputs — no line field leaks through. */
    public static CensusReading of(TraceCensusLine line) {
        return classify(line.state(), line.artifactCount(), line.linkCount());
    }
}
