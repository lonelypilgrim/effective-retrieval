package io.effective.retrieval.core.api.model;

import java.util.List;

/**
 * Closed shared diagnostic-code namespace for the Feature-105 source-content search (the {@code source.*}
 * family). Owned by the source-content search service, NOT a plugin (no plugin is involved) and NOT
 * {@code index.*} (that namespace is indexing correctness). The holder lives in core-api so both
 * {@code retrieval-core-runtime} (the service) and {@code retrieval-mcp} (the tool) reference the same
 * constants.
 *
 * <p>Producer for all source-search diagnostics is {@code source-content-search}.
 *
 * @since 105
 */
public final class SourceDiagnosticCodes {

    /** WARN: the query was blank/empty; the scan returns zero hits rather than scanning for the empty string. */
    public static final String EMPTY_QUERY = "source.empty_query";

    /**
     * WARN: RESERVED for the deferred v1.1 bounded-regex mode (pattern exceeds the length/complexity bound or
     * the scan timed out). v1 ships literal-substring matching only and does NOT emit this code.
     */
    public static final String PATTERN_REJECTED = "source.pattern_rejected";

    /** INFO: a supplied narrowing (path prefix/glob/extension) matched no files in the selected file set. */
    public static final String SCOPE_EMPTY = "source.scope_empty";

    /**
     * WARN: the caller's narrowing targeted at least one file that EXISTS on disk and that an
     * indexing-scope selection rule rejected — a profile exclude glob, an active generated-dir
     * default, a non-empty include list that did not admit it, or the built-in secret-skip
     * predicate. The rule kind (and, where one exists, the matched glob) travel in the diagnostic.
     *
     * <p>Feature 317 (FR-004/FR-005). Distinct from {@link #SCOPE_EMPTY}, which means the narrowing
     * selected nothing at all: this code asserts that something was there and a rule removed it.
     * That distinction is the point of the feature — it separates a configuration problem from an
     * absence of code, which previously looked identical.
     *
     * <p><b>Only ever emitted from an observed rejection</b>, never inferred from the rule set: a
     * narrowing that matches an exclude glob but selects no existing file stays {@link
     * #SCOPE_EMPTY}.
     *
     * @since 317
     */
    public static final String EXCLUDED_BY_RULE = "source.excluded_by_rule";

    /**
     * INFO: the caller's query is a composed code-shaped name, so a deterministic typed lane owns
     * that shape. Advisory only — feature 397 (ROADMAP {@code #253}) never changes, reorders or
     * withholds a lexical hit, and this diagnostic makes no claim about what the typed lane will
     * find. Its {@code message} and {@code recommendedAction} are constants, so the bytes it adds
     * cannot grow with caller input.
     *
     * @since 397
     */
    public static final String IDENTIFIER_SHAPED_QUERY = "source.identifier_shaped_query";

    /** Producer name carried by every source-content search diagnostic. */
    public static final String PRODUCER = "source-content-search";

    private static final List<String> ALL =
            List.of(EMPTY_QUERY, PATTERN_REJECTED, SCOPE_EMPTY, EXCLUDED_BY_RULE,
                    IDENTIFIER_SHAPED_QUERY);

    private SourceDiagnosticCodes() {
    }

    /**
     * The complete closed {@code source.*} code set (catalog / contract drift guards).
     *
     * <p>Added by feature 317 alongside {@link #EXCLUDED_BY_RULE}, matching the
     * {@code SearchDiagnosticCodes.all()} / {@code ResolveDiagnosticCodes.all()} /
     * {@code FragmentDiagnosticCodes.all()} precedent. A namespace that grows without a closed set
     * is how the next code ships undocumented.
     *
     * @since 317
     */
    public static List<String> all() {
        return ALL;
    }
}
