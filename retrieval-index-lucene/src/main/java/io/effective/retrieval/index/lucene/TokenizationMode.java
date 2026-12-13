package io.effective.retrieval.index.lucene;

/**
 * Feature 351 (ROADMAP #205): which analysis shape the three weighted BM25F fields
 * ({@code headingText} / {@code bodyText} / {@code codeRefsText}) are indexed and queried under.
 *
 * <p>Two values, and deliberately only two. A closed enum here does NOT contradict Constitution
 * principle II — that principle forbids closed enums for <em>plugin-defined</em> artifact kinds and
 * link types in core APIs. This is a core engine setting with exactly two implementations, and an
 * unrecognised third value must produce a diagnostic rather than silently become an extension point.
 *
 * <p><b>The mode is index shape, not a query option.</b> An inverted index matches only where the
 * write side and the read side agree on the token boundary, so the same value MUST drive both
 * analyzers (FR-015) and MUST be stamped into the index commit metadata
 * ({@link LuceneIndexSchema#COMMIT_TOKENIZATION_MODE}) so a later open can refuse a disagreement
 * (FR-011/FR-012) instead of serving two vocabularies that never meet — which is precisely the
 * defect this feature exists to remove.
 *
 * <p>Parsing is case-SENSITIVE. A lenient parse would accept {@code "Identifier-Aware"} and quietly
 * diverge from what every test asserts; a setting whose accepted spelling is ambiguous is a setting
 * whose value cannot be reasoned about from the profile alone.
 */
enum TokenizationMode {

    /**
     * Stock {@link org.apache.lucene.analysis.standard.StandardAnalyzer} on every analyzed field,
     * plus the query-time {@code CamelCaseTokenExpander} union in BM25 — byte-for-byte the behaviour
     * that shipped before feature 351.
     */
    LEGACY("legacy"),

    /**
     * The word-delimiter chain on the three weighted fields only, and NO query-side expander in BM25.
     * Never both: running the index-side chain and the query-side expander together double-expands
     * and inflates {@code matchedTokens} (FR-014).
     */
    IDENTIFIER_AWARE("identifier-aware");

    /**
     * The default. Feature 351 landed on {@link #LEGACY} and reserved the change for published
     * evidence; this is that evidence.
     *
     * <p>Measured on the 43 Java tasks of SWE-bench Multilingual
     * ({@code benchmarks/swebench-java}), same corpus, same queries, same scoped ER configuration,
     * differing only in this setting:
     *
     * <pre>
     *                       Hit@1   Hit@5    R@5    R@10    MRR
     *   legacy              0.116   0.256   0.248   0.406   0.201
     *   identifier-aware    0.233   0.605   0.510   0.547   0.395
     * </pre>
     *
     * <p>Recall@5 doubles. It is the largest single retrieval improvement measured anywhere in that
     * work — larger than recovering source roots on two whole repositories — and it needed no code,
     * only this line. Leaving it off also made a plain BM25 baseline look SIGNIFICANTLY better than
     * ER (p = 0.0042); with the two tokenizations matched, BM25 wins no metric significantly and
     * loses the paired Recall@5 count 5-9 (p = 0.4240).
     *
     * <p>The mode is index shape, so an index built before this change carries the {@code legacy}
     * stamp and is REFUSED rather than mis-served — the stamp check (FR-011/FR-012) turns this into
     * a loud re-index prompt instead of two vocabularies that never meet.
     */
    static final TokenizationMode DEFAULT = IDENTIFIER_AWARE;

    private final String wireValue;

    TokenizationMode(String wireValue) {
        this.wireValue = wireValue;
    }

    /** The exact string written to {@code pluginSettings.search.tokenization} and to the index stamp. */
    String wireValue() {
        return wireValue;
    }

    /**
     * Resolves a wire value with no fallback. Returns {@code null} for anything unrecognised so the
     * caller can decide between "diagnose and default" (the profile path) and "refuse to serve" (the
     * index-stamp path) — two different obligations that must not share one silent default.
     *
     * <p>A {@code null} or blank input returns {@code null}: an absent stamp is not {@code legacy}.
     * After the schema bump no supported index can lack the stamp, so treating absence as legacy
     * would let a corrupt or hand-edited commit serve under a disagreeing analyzer.
     */
    static TokenizationMode fromWireValueOrNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        for (TokenizationMode mode : values()) {
            if (mode.wireValue.equals(trimmed)) {
                return mode;
            }
        }
        return null;
    }

    /** The accepted spellings, in declaration order, for diagnostic recovery hints. */
    static String acceptedValues() {
        StringBuilder builder = new StringBuilder();
        for (TokenizationMode mode : values()) {
            if (!builder.isEmpty()) {
                builder.append(" | ");
            }
            builder.append(mode.wireValue);
        }
        return builder.toString();
    }

    @Override
    public String toString() {
        return wireValue;
    }
}
