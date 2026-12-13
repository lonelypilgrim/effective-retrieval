package io.effective.retrieval.core.runtime.review;

import io.effective.retrieval.core.api.model.review.Candidate;
import java.util.List;

/**
 * Feature 212 (RC1a, research D10): a narrow search port over which {@link TargetResolver} resolves
 * {@code name}- and {@code path}-form targets. Kept free of Lucene (and any index) types so the
 * resolver is unit-testable with a stub.
 *
 * <p>Both methods return RANKED {@link Candidate}s — the order is the implementation's relevance
 * ranking — but ambiguity/exactness classification is the <em>resolver's</em> decision, not the port's.
 * Implementations MUST return a bounded list (no full-index scan) and MUST be deterministic for a fixed
 * index.
 */
public interface ReviewTargetSearch {

    /**
     * Find artifacts whose name or fully-qualified name matches {@code name}, ranked, bounded by
     * {@code cap}.
     *
     * @param name the symbol name (simple or fully-qualified)
     * @param cap  maximum candidates to return
     * @return ranked candidates (possibly empty), never {@code null}
     */
    List<Candidate> byName(String name, int cap);

    /**
     * Find artifacts whose project-root-relative source path matches {@code path}, ranked, bounded by
     * {@code cap}.
     *
     * @param path the source path (exact or normalized/suffix)
     * @param cap  maximum candidates to return
     * @return ranked candidates (possibly empty), never {@code null}
     */
    List<Candidate> byPath(String path, int cap);
}
