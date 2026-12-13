package io.effective.retrieval.core.api.model.claims;

import java.util.List;
import java.util.Objects;

/**
 * Feature 321 (FR-001 / FR-004): one structured assertion to fact-check against the graph.
 *
 * <p>Claims arrive <strong>structured</strong>, never as prose. That is not a convenience — it is
 * what keeps this surface out of the deferred free-prose-extraction lane. Feature 215's minimal
 * fixed-template parsing over design-doc fragments stays where it is and is not extended here.
 *
 * @param predicate the closed-vocabulary predicate (FR-010)
 * @param subject   the required subject reference
 * @param object    the object reference, for {@code links} / {@code reaches}; null otherwise
 * @param edgeType  exactly one relation, for {@code links} / {@code links-inbound}; null otherwise
 * @param edgeTypes a relation SET, for {@code reaches} only; empty means all followed types
 * @param kind      the asserted artifact kind, for {@code has-kind}
 * @param value     the allow-list / layer value, for the inherited 215 predicates
 * @param maxHops   the hop bound for {@code reaches}; null applies {@link #DEFAULT_MAX_HOPS}
 */
public record FactClaim(
        ClaimPredicate predicate,
        ClaimReference subject,
        ClaimReference object,
        String edgeType,
        List<String> edgeTypes,
        String kind,
        String value,
        Integer maxHops
) {

    /** FR-002: claims EVALUATED per call. Excess is reported as an exact omitted count. */
    public static final int MAX_CLAIMS_EVALUATED = 50;

    /**
     * FR-002: claims ACCEPTED per call. Deliberately far above {@link #MAX_CLAIMS_EVALUATED} — an
     * input bound equal to the evaluation cap would reject an over-cap batch at validation and make
     * the omitted-count path unreachable on that surface, which is a parity test that passes while
     * the surfaces genuinely differ. (Feature 215's schema has exactly that defect today.)
     */
    public static final int MAX_CLAIMS_ACCEPTED = 500;

    /** FR-008: applied when {@code maxHops} is absent. */
    public static final int DEFAULT_MAX_HOPS = 5;

    /** FR-008: above this is a malformed claim, never a silent clamp. */
    public static final int MAX_HOPS_CEILING = 10;

    /** FR-016: reaching this yields BUDGET_PARTIAL, never a negative. */
    public static final int REACHES_NODE_BUDGET = 50_000;

    /** FR-023: evidence items per verdict — at least one, at most three. */
    public static final int MAX_EVIDENCE_PER_RESULT = 3;

    /** Feature 496 (FR-007): the most candidates a not-found result carries. */
    public static final int MAX_CANDIDATES = 3;

    public FactClaim {
        Objects.requireNonNull(predicate, "predicate");
        Objects.requireNonNull(subject, "subject");
        edgeTypes = List.copyOf(edgeTypes == null ? List.of() : edgeTypes);
        edgeType = (edgeType == null || edgeType.isBlank()) ? null : edgeType.trim();
        kind = (kind == null || kind.isBlank()) ? null : kind.trim();
        value = value == null ? "" : value.trim();
    }

    /** The effective hop bound: the caller's, or {@link #DEFAULT_MAX_HOPS} when absent. */
    public int effectiveMaxHops() {
        return maxHops == null ? DEFAULT_MAX_HOPS : maxHops;
    }

    /**
     * Structural validation (RC-003). Returns the malformed-claim reason, or empty when well-formed.
     * Arity of the edge-type field is checked here rather than coerced: passing {@code edgeTypes} to
     * a single-relation predicate, or {@code edgeType} to {@code reaches}, means the caller asserted
     * something different from what they wrote.
     */
    public java.util.Optional<String> validationError() {
        // Feature 496 (FR-004): exists takes a subject and nothing else. Gated on EXISTS so every other predicate's
        // messages, and what it accepts, stay exactly as they were (FR-003).
        if (predicate == ClaimPredicate.EXISTS) {
            if (object != null) {
                return java.util.Optional.of("exists does not take 'object'");
            }
            if (kind != null) {
                return java.util.Optional.of("exists does not take 'kind'; put a kind hint on the subject reference");
            }
            if (!value.isEmpty()) {
                return java.util.Optional.of("exists does not take 'value'");
            }
        }
        if (predicate.takesObject() && predicate != ClaimPredicate.HAS_KIND && object == null) {
            return java.util.Optional.of(predicate.token() + " requires an object reference");
        }
        if (predicate.takesSingleEdgeType() && edgeType == null) {
            return java.util.Optional.of(predicate.token() + " requires 'edgeType' (exactly one relation)");
        }
        if (!predicate.takesSingleEdgeType() && edgeType != null) {
            return java.util.Optional.of(predicate.token() + " does not take 'edgeType'"
                    + (predicate.takesEdgeTypeSet() ? "; use 'edgeTypes' (a set)" : ""));
        }
        if (!predicate.takesEdgeTypeSet() && !edgeTypes.isEmpty()) {
            return java.util.Optional.of(predicate.token() + " does not take 'edgeTypes'"
                    + (predicate.takesSingleEdgeType() ? "; use 'edgeType' (exactly one)" : ""));
        }
        if (predicate == ClaimPredicate.HAS_KIND && kind == null) {
            return java.util.Optional.of("has-kind requires 'kind'");
        }
        if (maxHops != null && predicate != ClaimPredicate.REACHES) {
            return java.util.Optional.of(predicate.token() + " does not take 'maxHops'");
        }
        if (maxHops != null && (maxHops <= 0 || maxHops > MAX_HOPS_CEILING)) {
            return java.util.Optional.of("maxHops must be between 1 and " + MAX_HOPS_CEILING
                    + " (was " + maxHops + "); it is never silently clamped");
        }
        if ((predicate == ClaimPredicate.DEPENDS_ONLY_ON || predicate == ClaimPredicate.LIVES_IN_LAYER)
                && value.isEmpty()) {
            return java.util.Optional.of(predicate.token() + " requires a non-empty 'value'");
        }
        return java.util.Optional.empty();
    }
}
