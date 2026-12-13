package io.effective.retrieval.size;

/**
 * The stable diagnostic tokens of the hot-class size gate.
 *
 * <p>Fixed as a contract <em>before</em> implementation so the suite's exact assertions are written
 * against an agreed vocabulary rather than against whatever wording the first implementation
 * happened to emit. Each is a bare uppercase token emitted as the first word of its line, so a grep
 * over build output is unambiguous. Changing any value here is a contract change and must move
 * {@code specs/324-hot-class-size/contracts/hot-class-size-markers.md} in the same commit.
 */
public final class Markers {

    /** All pins measured and equal. Accompanied by counts — never emitted as a bare boolean. */
    public static final String OK = "HOT_CLASS_SIZE_OK";

    /** Measured &gt; pin. Names file, metric, measured, pin. */
    public static final String GROWTH = "HOT_CLASS_SIZE_GROWTH";

    /**
     * Measured &lt; pin. Names file, metric, measured, pin.
     *
     * <p>Distinct from {@link #GROWTH} on purpose: this is the marker that makes ROADMAP #144's
     * decomposition lower the pin instead of leaving a slack one behind.
     */
    public static final String STALE_PIN = "HOT_CLASS_SIZE_STALE_PIN";

    /**
     * A tracked file is missing, unreadable or unparseable, or the reactor root is unknown.
     *
     * <p>Names the file (or the property) and the reason. There is deliberately no measured value
     * to report: a guard that answered "zero" here would satisfy every pin from below and report a
     * green freeze over a file it could not read.
     */
    public static final String CANNOT_MEASURE = "HOT_CLASS_SIZE_CANNOT_MEASURE";

    /** The inventory is absent, empty, or violates its shape. Names the line and the fault. */
    public static final String MALFORMED_INVENTORY = "HOT_CLASS_SIZE_MALFORMED_INVENTORY";

    private Markers() {}
}
