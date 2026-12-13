package io.effective.retrieval.core.api.model.structural;

import java.util.List;

/**
 * Feature 272 — the closed, namespaced diagnostic-code vocabulary for {@code structural_search}.
 * Mirrors {@code GraphQueryDiagnosticCodes}: {@code namespace.name} constants validated by the shared
 * {@code NamespacedName} convention and registered into the runtime {@code SchemaRegistry}.
 *
 * <p>Increment 1 ships the registry-startup codes and the index-time code; the validator-rejection
 * and advisory codes (Increment 2) are added when their producers land. The on-the-wire short tokens
 * (the {@code structural_search.schema.json} {@code x-*-codes} lists) are the suffix after
 * {@link #NAMESPACE}{@code .}.
 */
public final class StructuralSearchDiagnosticCodes {

    /** The namespace prefix every structural-search diagnostic code carries. */
    public static final String NAMESPACE = "structural_search";

    // --- Registry-startup fail-fast codes (Increment 1) -----------------------------------------

    /**
     * Two declarations of the same {@code (kind, attribute)} differ in cardinality/matchStyle/
     * confidence (FR-013). Fail-fast at registry build.
     */
    public static final String ATTRIBUTE_CONFLICT = NAMESPACE + ".structural_attribute_conflict";

    /**
     * A declared attribute key is blank, equals the reserved {@code kind}, or contains a {@code .} or a
     * Lucene wildcard metacharacter ({@code *}/{@code ?}) — which would break the injective
     * {@code attr.<key>} field name. Fail-fast at registry build.
     */
    public static final String ATTRIBUTE_ILLEGAL_KEY = NAMESPACE + ".structural_attribute_illegal_key";

    /** A declared {@code kind} is not a registered artifact kind. Fail-fast at registry build. */
    public static final String ATTRIBUTE_UNKNOWN_KIND = NAMESPACE + ".structural_attribute_unknown_kind";

    // --- Index-time code (Increment 1) ----------------------------------------------------------

    /**
     * A declared attribute's runtime value is non-scalar (a {@code Map}/nested structure, not a
     * {@code String}/{@code Number}/{@code Boolean}/{@code enum} or a {@code Collection} thereof). That
     * one attribute is skipped for that artifact; the corpus is never aborted.
     */
    public static final String NON_SCALAR_ATTRIBUTE = NAMESPACE + ".non_scalar_attribute";

    // --- Validator-rejection codes (Increment 2) ------------------------------------------------

    /** A leaf key is neither {@code kind} nor a registered structural attribute (FR-007). */
    public static final String UNKNOWN_ATTRIBUTE = NAMESPACE + ".unknown_attribute";

    /**
     * An attribute leaf is not declared for any kind in its conjunctive kind-context (a non-empty
     * context), FR-008.
     */
    public static final String ATTRIBUTE_KIND_MISMATCH = NAMESPACE + ".attribute_kind_mismatch";

    /**
     * Conjunctive {@code kind} globs have an empty intersection over the registered-kind universe
     * (e.g. {@code java.method} AND {@code java.class}), FR-010a.
     */
    public static final String CONTRADICTORY_KIND = NAMESPACE + ".contradictory_kind";

    /** A {@code *}/{@code ?} metacharacter value on an {@code EXACT}-declared attribute (FR-004a). */
    public static final String GLOB_ON_EXACT_ATTRIBUTE = NAMESPACE + ".glob_on_exact_attribute";

    /**
     * An OR-branch with neither a {@code kind} leaf nor a literal-bearing leaf (a glob with a
     * contiguous run of ≥3 non-metacharacter characters), FR-009.
     */
    public static final String UNBOUNDED_PREDICATE = NAMESPACE + ".unbounded_predicate";

    /** The predicate tree exceeds the depth (8) or node-count (64) bound (FR-010c). */
    public static final String PREDICATE_TOO_LARGE = NAMESPACE + ".predicate_too_large";

    /** An empty {@code And}/{@code Or}, a missing root, or an unknown operator (FR-010). */
    public static final String MALFORMED_PREDICATE = NAMESPACE + ".malformed_predicate";

    // --- Advisory runtime code (Increment 2) — fires on a SUCCESSFUL execution, not a rejection ---

    /**
     * A branch whose sole literal-bearing constraints begin with a wildcard (leading-wildcard scan,
     * slower) — advisory performance signalling that does NOT change the match results (FR-025a).
     */
    public static final String LEADING_WILDCARD_SCAN = NAMESPACE + ".leading_wildcard_scan";

    private static final List<String> ALL = List.of(
            ATTRIBUTE_CONFLICT,
            ATTRIBUTE_ILLEGAL_KEY,
            ATTRIBUTE_UNKNOWN_KIND,
            NON_SCALAR_ATTRIBUTE,
            UNKNOWN_ATTRIBUTE,
            ATTRIBUTE_KIND_MISMATCH,
            CONTRADICTORY_KIND,
            GLOB_ON_EXACT_ATTRIBUTE,
            UNBOUNDED_PREDICATE,
            PREDICATE_TOO_LARGE,
            MALFORMED_PREDICATE,
            LEADING_WILDCARD_SCAN
    );

    /** The Increment-2 validator-rejection codes (every rejection path, FR-007..FR-010c). */
    private static final List<String> REJECTION_CODES = List.of(
            UNKNOWN_ATTRIBUTE,
            ATTRIBUTE_KIND_MISMATCH,
            CONTRADICTORY_KIND,
            GLOB_ON_EXACT_ATTRIBUTE,
            UNBOUNDED_PREDICATE,
            PREDICATE_TOO_LARGE,
            MALFORMED_PREDICATE
    );

    private StructuralSearchDiagnosticCodes() {
    }

    /** The closed list of ALL structural-search codes (registry-startup + index-time + Inc-2). */
    public static List<String> all() {
        return ALL;
    }

    /** The Increment-2 validator-rejection codes (FR-007..FR-010c). */
    public static List<String> rejectionCodes() {
        return REJECTION_CODES;
    }
}
