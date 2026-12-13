package io.effective.retrieval.core.runtime.schema;

import io.effective.retrieval.core.api.model.claims.NegativeClaimPosture;
import java.util.Collection;

/**
 * Feature 339 (FR-006, FR-015) — folds a query's resolved TYPE SCOPE into one merged negative-claim
 * posture for {@code CompletenessView}.
 *
 * <p>This lives here rather than on {@link EdgeTypeRegistry} because the registry's public surface is
 * {@code build}/{@code all}/{@code lookup}/{@code knownTypes}/{@code isKnownType} and its OPEN-wins
 * accumulator is private and build-time only. There is deliberately no set-merging accessor on the
 * registry: the fold is a property of a *query*, not of the schema.
 *
 * <p><strong>Scope, not observed hops.</strong> Callers pass the set of link types the query COULD have
 * traversed — the requested filter when there is one, the full registered set otherwise — already resolved
 * (so a caller's empty filter meaning "all types" has been expanded before it gets here). Passing the types
 * observed in the rows instead would make the posture vanish on an empty result, which is exactly the case
 * the completeness block exists for.
 */
public final class NegativeClaimPostureFold {

    private NegativeClaimPostureFold() {
    }

    /**
     * @param registry the edge-type registry; may be null, which is treated as "nothing declared".
     * @param scope    the resolved type scope. Must already be expanded — this method never interprets an
     *                 empty set as "all types".
     * @return the merged posture, or <strong>null when the scope is empty</strong>, meaning the posture key
     *         is omitted. Null rather than a value because {@link NegativeClaimPosture#merge} is OPEN-wins
     *         and therefore has CLOSED as its identity: folding an empty set would return CLOSED and assert
     *         that a query constrained to no relation at all had proven an absence.
     */
    public static NegativeClaimPosture merge(EdgeTypeRegistry registry, Collection<String> scope) {
        if (scope == null || scope.isEmpty()) {
            return null;
        }
        NegativeClaimPosture merged = null;
        for (String type : scope) {
            // An unresolvable name is a relation whose completeness nobody has asserted, so it counts as
            // OPEN rather than being skipped. Skipping would let a typo raise the scope to CLOSED and
            // manufacture an absence claim.
            NegativeClaimPosture posture = registry == null
                    ? NegativeClaimPosture.defaultPosture()
                    : registry.lookup(type)
                            .map(descriptor -> descriptor.negativeClaimPosture())
                            .orElse(NegativeClaimPosture.defaultPosture());
            merged = merged == null ? posture : NegativeClaimPosture.merge(merged, posture);
        }
        return merged;
    }
}
