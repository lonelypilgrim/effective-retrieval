package io.effective.retrieval.core.runtime.claims;

import java.util.List;

/**
 * Feature 321: the {@code no-cycle} predicate's only dependency on module-level architecture facts,
 * expressed as a narrow interface the CALLER supplies.
 *
 * <p>This exists to keep the layering honest. The cycle facts live in
 * {@code ...runtime.review.ArchitectureFactsIndex}, and the claim engine was lifted OUT of the review
 * package precisely so the new surface would not depend on it (research D2). Having
 * {@code ClaimEvaluator} import the review package would re-invert exactly what the lift fixed, so
 * the dependency is inverted instead: {@code claims} declares what it needs, {@code review} supplies
 * it, and a caller with no cycle facts at all passes {@code null} and gets
 * {@link io.effective.retrieval.core.api.model.claims.ClaimVerdict#NOT_REPRESENTABLE} — which is the
 * honest answer, and the same one feature 215 gave.
 */
public interface ModuleCycleOracle {

    /** True iff module-level facts exist for {@code module}; false ⇒ NOT_REPRESENTABLE. */
    boolean knowsModule(String module);

    /** The dependency cycle {@code module} participates in, or an EMPTY list when acyclic. */
    List<String> cyclePath(String module);
}
