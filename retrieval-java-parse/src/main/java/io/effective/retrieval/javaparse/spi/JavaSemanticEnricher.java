package io.effective.retrieval.javaparse.spi;

import java.util.List;
import java.util.Optional;

/**
 * Feature 241 (FR-006, contracts/enricher-spi.md): the neutral, identity-keyed SPI through which a
 * resolver contributes additional type/method facts to extraction WITHOUT introducing any JavaParser
 * AST into its signatures, so additional resolvers (later OpenRewrite type attribution) can plug in
 * without touching extractors.
 *
 * <p>Contract:
 * <ul>
 *   <li>Every returned fact carries a {@link io.effective.retrieval.core.api.model.Confidence}
 *       ≤ {@code INFERRED} (never {@code EXACT}); enrichment may only RAISE an existing link's
 *       confidence, never lower it (FR-007). The fact records validate this.</li>
 *   <li><b>Join determinism (FR-017):</b> a zero source match yields {@link Optional#empty()}; a
 *       multiple match (overloads, duplicate FQN, erasure) resolves by a deterministic documented
 *       rule or is SKIPPED with a diagnostic — never an ambiguous result. Identical input yields
 *       identical output.</li>
 * </ul>
 */
public interface JavaSemanticEnricher {

    /** The stable identity of this enricher. */
    EnricherId id();

    /** Whether this enricher can contribute facts for the run (e.g. bytecode roots resolve). */
    boolean isAvailable(EnricherContext context);

    /** Resolve type facts for an FQN, or empty when not resolvable or ambiguous (FR-017). */
    Optional<TypeFacts> resolveType(TypeQuery query);

    /** Resolve method facts for an FQN + descriptor, or empty when not resolvable or ambiguous (FR-017). */
    Optional<MethodFacts> resolveCall(CallQuery query);

    /**
     * Feature 242 (FR-006/FR-020, D4/D5): resolve the caller-scoped {@link CallSiteQuery} to a single
     * declaring-type call target, or empty when not resolvable (no fresh bytecode for the caller, an
     * ambiguous bucket with &gt;1 distinct target, an external/unmapped target, or a synthetic caller).
     * Additive {@code default} so existing (241) enrichers compile unchanged — only the ASM lane
     * overrides it in Phase 1.
     */
    default Optional<CallTargetFacts> resolveCallSite(CallSiteQuery query) {
        return Optional.empty();
    }

    /**
     * Feature 244 (FR-001/FR-002): enumerate the distinct callee signatures the given caller invokes in its
     * fresh bytecode, in a TOTAL deterministic order (by name, then arity). The broad-mint pass pairs each
     * signature back through {@link #resolveCallSite} to reuse the single-target / ambiguity / staleness
     * gate. Returns empty when the caller has no recorded bytecode. Additive {@code default} (empty) so
     * existing enrichers compile unchanged — only the ASM lane overrides it.
     */
    default List<CalleeSignature> callsFrom(CallerQuery query) {
        return List.of();
    }

    /**
     * Feature 302 (FR-007): the compiler-attributed source lines of the given caller's invokes of
     * {@code (calleeName, calleeArity)}, ascending and distinct.
     *
     * <p>Used by the broad-mint pass to pick WHICH candidate AST node to anchor to when several share a
     * name and arity. It is a pure lookup that emits NO diagnostic, which is what lets that pass probe for
     * an anchor BEFORE attempting resolution — resolving first would emit ambiguity diagnostics for a whole
     * population of signatures that are silent today.
     *
     * <p>Returns empty when the caller has no recorded bytecode, when its bytecode is stale (source wins),
     * or when no line information is present (e.g. compiled {@code -g:none}). Never includes lines from
     * {@code invokedynamic} or {@code lambda$}-body frames — those lanes are fenced out of line-based
     * decisions (feature 302 FR-009). Additive {@code default} (empty) so existing enrichers compile
     * unchanged and behave as "no line information", which routes to the pre-302 behavior.
     */
    default List<Integer> callSiteLines(CallerQuery query, String calleeName, int calleeArity) {
        return List.of();
    }

    /**
     * Feature 245 (Phase 3a, FR-005): enumerate the distinct method-reference targets the given caller decodes
     * from its fresh bytecode (from {@code invokedynamic} {@code LambdaMetafactory} bootstraps), in a TOTAL
     * deterministic order. Each target is a single unambiguous compiler-resolved method, so the plugin resolves
     * it directly to a project artifact (no bucket disambiguation, unlike {@link #callsFrom}). Returns empty
     * when the caller has no recorded method references or its bytecode is stale. Additive {@code default}
     * (empty) so existing enrichers compile unchanged — only the ASM lane overrides it.
     */
    default List<MethodReferenceFacts> methodReferencesFrom(CallerQuery query) {
        return List.of();
    }

    /**
     * Feature 246 (Phase 3b, FR-003): enumerate the union of regular invokes made INSIDE the lambda bodies
     * of the given enclosing member (the {@code lambda$<enclosing>$<n>} synthetic methods), in a TOTAL
     * deterministic order. The query's {@code callerArity} is IGNORED — the lambda map is name-keyed (the
     * {@code lambda$} segment carries no arity), so overloaded enclosing members share one enumeration that
     * the plugin disambiguates by its per-declaration AST anchor gate (FR-016). Each invoke names a single
     * compiler-resolved target, so the plugin resolves it directly via {@code declaringMethod} (no bucket).
     * Returns empty when the enclosing member has no recorded lambda invokes or its class bytecode is stale.
     * Additive {@code default} (empty) so existing enrichers compile unchanged — only the ASM lane overrides.
     */
    default List<LambdaCallFacts> lambdaCallsFrom(CallerQuery query) {
        return List.of();
    }
}
