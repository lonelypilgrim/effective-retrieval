package io.effective.retrieval.size;

/**
 * The three dimensions a tracked hot class is frozen on.
 *
 * <p>These token spellings are contract, not prose: they are the values that appear in the metric
 * column of {@code hot-class-size-pins.tsv}, and any other token there is a malformed inventory
 * rather than an unknown-metric skip. A skipped row is an un-tracked file.
 *
 * @see <a href="../../../../../../../../specs/324-hot-class-size/contracts/hot-class-size-markers.md">the marker contract</a>
 */
public enum SizeMetric {

    /**
     * Total physical lines: the count of line terminators, the number {@code wc -l} reports.
     *
     * <p>Blank lines and comments are included. Every way of gaming this moves the count
     * <em>up</em>, into failure, never down into a false pass. A file whose last line carries no
     * terminator reads one lower than its visible line count — the same value {@code wc -l} gives.
     */
    LINES,

    /**
     * Public methods declared <em>directly</em> on the compilation unit's primary type.
     *
     * <p>Constructors are excluded and nested types are not descended into. That is not a
     * simplification, it is the whole point: a {@code ^    public } grep over
     * {@code RetrievalService.java} returns 72 declarations containing a {@code (}, being 58
     * methods plus 4 constructors plus 10 public nested {@code record} declarations — and that
     * over-count is exactly how ROADMAP #141 came to claim the class has "80 public methods".
     */
    PUBLIC_METHODS,

    /**
     * Constructors declared <em>directly</em> on the compilation unit's primary type, at
     * <b>every</b> visibility — public, package-private and private alike — with nested types not
     * descended into.
     *
     * <p>Counting non-public declarations is not thoroughness for its own sake. The only callers of
     * {@code RetrievalService}'s two widest constructors are tests in its own package
     * ({@code AppendixPlacementServiceTest.java:465}, {@code TieBreakServiceTest.java:347}), so a
     * public-only pin would be vacuous against the pathology this metric exists to freeze: the next
     * feature could add a package-private ninth-argument overload and every caller would still
     * compile.
     *
     * <p>Feature 330 added this metric because neither dimension above can see the growth it
     * catches. {@link #PUBLIC_METHODS} excludes constructors by type — a constructor is a
     * {@code ConstructorDeclaration}, not a {@code MethodDeclaration}. {@link #LINES} misses an
     * <em>LOC-neutral</em> overload, one added in place of an equal number of deleted lines. The
     * arity of {@code RetrievalService} grew 6 → 7 → 8 that way, once per feature that needed a seam
     * injectable, and each of those two overloads has exactly one caller.
     */
    CONSTRUCTORS
}
