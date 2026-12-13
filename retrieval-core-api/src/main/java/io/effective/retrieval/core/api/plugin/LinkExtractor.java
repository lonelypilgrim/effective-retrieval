package io.effective.retrieval.core.api.plugin;

import io.effective.retrieval.core.api.model.Link;
import java.util.List;
import java.util.Set;

public interface LinkExtractor {
    List<Link> extract(LinkContext context);

    /**
     * Feature 163 (FR-001/FR-004/FR-010, D1/D4): whether THIS extractor's link emission for THIS run
     * may be bounded to a resolution-aware closure of the change set (so the incremental path re-parses
     * only the closure and reloads the rest of this extractor's raw links from the cache).
     *
     * <p>Returns {@code false} by default — the safe baseline: an extractor that does NOT opt in keeps
     * unconditional re-link-all. Only a SOURCE-FILE-LOCAL, re-parsing extractor that also records its
     * per-file consulted resolution keys via {@link LinkContext#recordResolutionKeys(String, java.util.Set)}
     * (the closure's correctness basis) should return {@code true}. It MUST return {@code false} when a
     * resolution mode the closure cannot cover is active (e.g. a type-hierarchy symbol solver, FR-010),
     * forcing re-link-all for that run.
     *
     * <p>Bounding is per-EXTRACTOR, NOT per-plugin: a plugin with one re-parsing extractor and several
     * artifact-driven ones returns {@code true} only for the re-parsing one, so the artifact-driven
     * extractors are never closure-restricted (which would drop their non-closure links — RISK-2).
     */
    default boolean boundedRelinkSafe(LinkContext context) {
        return false;
    }

    /**
     * Feature 332 (ROADMAP #151, FR-001/FR-002/FR-004): the link types this extractor OWNS across the
     * whole project when it is bounded — the set used to decide which cached links to reload for files
     * OUTSIDE the closure.
     *
     * <p><b>This must be DECLARED, never inferred.</b> Before feature 332 the core derived the set
     * from the links the extractor happened to emit during the run
     * ({@code cachedBoundedLinkTypes ∪ boundedLinkTypesThisRun}). A closure whose files emit no links
     * — an exception class, an interface, a constants holder, or a comment-only edit to one — then
     * produced an EMPTY ownership set, and every cached link the extractor owned was silently
     * discarded. Measured on ofbiz-framework: 83,282 {@code calls} edges to zero, permanently, with no
     * diagnostic.
     *
     * <p>Returning an empty set (the default) means <b>"do not bound me"</b>, NOT "I own nothing". An
     * extractor that reports {@link #boundedRelinkSafe} {@code == true} while declaring nothing is
     * NOT bounded: it keeps unrestricted re-link-all — correct, merely slower — and the core emits
     * {@code index.bounded_relink_ownership_undeclared}. Opting into bounding must never be able to
     * cost links on its own.
     *
     * <p>Implementors MUST return the type strings their emitted links actually carry, and SHOULD
     * reference the same constant the links are built from rather than restating a literal — a
     * restated literal can drift from the emitter, and the drift is silent link loss.
     */
    default Set<String> boundedOwnedLinkTypes(LinkContext context) {
        return Set.of();
    }
}
