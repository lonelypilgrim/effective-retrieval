package io.effective.retrieval.core.api.model;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Feature 345 (FR-006/FR-019/FR-020/FR-022/FR-034, plan R12) — the completeness field group: how much
 * of what the index run SAW it actually turned into artifacts.
 *
 * <p>A separate axis from {@code freshness}. {@link #value} is never derived from the aggregate and the
 * aggregate is never inferred from the ratio: a 4%-complete current index stays {@code FRESH}, because
 * a low-but-non-zero ratio is a completeness fact, not a coverage violation (FR-030).
 *
 * <h2>Why {@code value} is a {@code String} computed here</h2>
 *
 * <p>MCP and the CLI must render the SAME characters for one generation (FR-026). If each surface
 * formatted a {@code double}, {@code "0.046"} and {@code "0.0458"} would both pass their own tests
 * while breaking parity. So the ratio is computed exactly once, here, as
 * {@code BigDecimal … divide(…, 4, HALF_UP).toPlainString()}, and both surfaces render the stored
 * string. {@code String.format("%.4f", …)} is FORBIDDEN: it is locale-sensitive and emits
 * {@code "0,0458"} under a comma-decimal default locale, so two processes on one machine could
 * disagree.
 *
 * <h2>The two honesty clamps</h2>
 *
 * <p>Rounding must never assert completeness the counts do not support. {@code 26,499 / 26,500} rounds
 * to {@code 1.0000} at four digits on the spec's own largest corpus, which would publish "complete"
 * for an index missing a file — so:
 *
 * <ul>
 *   <li>{@code numerator < denominator} ⇒ never {@code 1.0000} (clamped to {@code 0.9999});</li>
 *   <li>{@code numerator > 0} ⇒ never {@code 0.0000} (clamped to {@code 0.0001}).</li>
 * </ul>
 *
 * <p>Therefore {@code 0.0000} means EXACTLY {@code numerator == 0} and {@code 1.0000} means EXACTLY
 * {@code numerator == denominator}.
 *
 * <h2>Absence</h2>
 *
 * <p>A zero denominator, a generation with no census, a legacy marker-absent generation and an
 * in-flight job all publish the literal {@link #UNKNOWN}, with {@code numerator} and
 * {@code denominator} still published as {@code 0}. Reporting {@code 0%}, {@code 100%}, "complete", or
 * OMITTING the field are each falsifying outcomes: an absent field reads as "fine".
 *
 * <p>FR-006 is discharged structurally — the ratio has no representation outside this group, so no
 * surface can emit a bare percentage.
 *
 * @param value the literal {@link #UNKNOWN}, or a plain decimal with exactly four fraction digits
 * @param numerator distinct walked files that contributed at least one artifact, INTERSECTED with the
 *                  denominator set (the intersection is load-bearing: an artifact's source path can
 *                  name a library-resolved file the walk never saw)
 * @param denominator distinct walked files matched by at least one active extractor's declared type
 *                    domain, over the project-root walk after profile and secret exclusion
 * @param basisLabel always {@link #BASIS_LABEL}; published even on {@code UNKNOWN} groups so a reader
 *                   always knows which basis the absent value would have used
 * @param partialWalk true when the inventory walk hit an {@code IOException} and is therefore
 *                    incomplete — without it a truncated inventory is indistinguishable from a small
 *                    project
 * @since 345
 */
public record Completeness(
        String value,
        int numerator,
        int denominator,
        String basisLabel,
        boolean partialWalk
) {

    /** The literal published in {@link #value} when the ratio is not defined. Never {@code null}. */
    public static final String UNKNOWN = "UNKNOWN";

    /**
     * The one exact, stable token naming the FR-034 pair. Asserted by string equality, so a reworded
     * label is a test failure rather than a silent contract change.
     */
    public static final String BASIS_LABEL = "artifact_contributing_files_over_type_domain_matched_files";

    /** Fraction digits in {@link #value}. Four distinguishes one file in 10,000. */
    private static final int SCALE = 4;

    private static final String ONE = "1.0000";
    private static final String ZERO = "0.0000";
    private static final String JUST_BELOW_ONE = "0.9999";
    private static final String JUST_ABOVE_ZERO = "0.0001";

    public Completeness {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("completeness value is required (UNKNOWN, not absent)");
        }
        if (numerator < 0 || denominator < 0) {
            throw new IllegalArgumentException("completeness counts must be >= 0");
        }
        if (numerator > denominator) {
            throw new IllegalArgumentException(
                    "completeness numerator (" + numerator + ") must be <= denominator (" + denominator
                            + "); the numerator is intersected with the denominator set");
        }
        if (basisLabel == null || basisLabel.isBlank()) {
            throw new IllegalArgumentException("basisLabel is required");
        }
    }

    /**
     * The completeness group for a measured census.
     *
     * @throws IllegalArgumentException when {@code numerator > denominator} — that means the R4
     *                                  intersection was dropped, and a completeness group must never
     *                                  publish a ratio above one
     */
    public static Completeness of(int numerator, int denominator, boolean partialWalk) {
        if (numerator < 0 || denominator < 0) {
            throw new IllegalArgumentException("completeness counts must be >= 0");
        }
        if (numerator > denominator) {
            throw new IllegalArgumentException(
                    "completeness numerator (" + numerator + ") must be <= denominator (" + denominator + ")");
        }
        if (denominator == 0) {
            return unknown(partialWalk);
        }
        return new Completeness(render(numerator, denominator), numerator, denominator, BASIS_LABEL,
                partialWalk);
    }

    /**
     * The completeness group for a generation whose ratio is not defined — no census, a legacy
     * marker-absent generation, an in-flight job, or a zero denominator. Both scalars are published as
     * {@code 0}: they are absent information, and omitting them would read as "fine".
     */
    public static Completeness unknown(boolean partialWalk) {
        return new Completeness(UNKNOWN, 0, 0, BASIS_LABEL, partialWalk);
    }

    /** {@link #unknown(boolean)} with no partial-walk claim. */
    public static Completeness unknown() {
        return unknown(false);
    }

    private static String render(int numerator, int denominator) {
        String rendered = BigDecimal.valueOf(numerator)
                .divide(BigDecimal.valueOf(denominator), SCALE, RoundingMode.HALF_UP)
                .toPlainString();
        if (ONE.equals(rendered) && numerator != denominator) {
            return JUST_BELOW_ONE;
        }
        if (ZERO.equals(rendered) && numerator > 0) {
            return JUST_ABOVE_ZERO;
        }
        return rendered;
    }
}
