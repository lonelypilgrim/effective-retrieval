package io.effective.retrieval.core.runtime.service.search;

import java.util.Comparator;

/**
 * Feature 311 (ROADMAP #91): the named total order that decides <b>which</b> candidates survive graph
 * expansion's two bounded selections — the per-seed quota ({@code MAX_PER_SEED}) and the global cap
 * ({@code MAX_INJECTED}).
 *
 * <p><b>Why this is a seam and not a constant.</b> Feature 280 hard-coded one order,
 * {@code (score desc, artifactId asc)}, at both selections. That is sound when scores differ and
 * arbitrary when they do not — and on the query family this programme serves, they do not. A
 * candidate scores {@code seed score × edge confidence}; when a query names a subject that resolves
 * {@code EXACT} and the reverse edges to its callers are {@code EXACT}, every candidate scores
 * exactly {@code 1.0}, the score component is constant, and both selections degenerate to
 * <b>alphabetical order by identifier</b>. Measured on {@code moat-06}: {@code OpenmrsUtil}'s 86
 * declared members carry 344 reverse {@code calls} edges from 295 distinct callers, 25 are drawn by
 * name, and <b>none</b> of the row's ten committed ground-truth callers is returned — while
 * {@code census/member-reachability.json} proves all ten are reachable. A selection failure, not a
 * coverage one.
 *
 * <p><b>Contract (binding, {@code contracts/tie-break-rule.md} T1–T8; every clause asserted for every
 * registered rule by one parameterized test, so a rule added later cannot silently violate them):</b>
 * <ul>
 *   <li><b>T1 totality</b> — {@code compare(a,b) == 0} <i>iff</i> {@code a.artifactId().equals(b.artifactId())}.
 *       No two distinct candidates ever compare equal, so the output does not depend on the sort's
 *       own stability or on seed iteration order. (Since 528 two candidates with one id may differ on
 *       {@link TieBreakCandidate#declaredFollow()}; no sort input carries such a pair, because the
 *       reranker removes duplicate ids before it sorts.)</li>
 *   <li><b>T2</b> — antisymmetric and transitive.</li>
 *   <li><b>T3 score dominates</b> — a strictly higher score always wins, whatever the later
 *       components say. This breaks <i>ties</i>; the name is not decoration.</li>
 *   <li><b>T4</b> — {@link TieBreakCandidate#artifactId()} ascending is the last component.</li>
 *   <li><b>T5</b> — sorting a shuffled input yields a byte-identical output.</li>
 *   <li><b>T6 purity</b> — reads only the {@link TieBreakCandidate} accessors; no I/O, no
 *       snapshot, no state across calls.</li>
 *   <li><b>T7</b> — {@link #name()} is stable and equals the registry key.</li>
 *   <li><b>T8</b> — orders candidates, never mutates one (FR-006).</li>
 * </ul>
 *
 * <p>Not an enum, deliberately: the constitution forbids closed enums in core contracts, and a closed
 * set would make a test-only rule unselectable — which is exactly the defect feature 310's first
 * {@code diff} gate found in its sibling seam, where a statically-resolved registry left a test-only
 * strategy unable to govern a <i>served</i> order.
 */
public interface TieBreakRule {

    /**
     * The stable registry key, and the value reported in the {@code tie_break.applied} diagnostic's
     * {@code rule} field. The two shipped names are exactly {@code alphabetical} and
     * {@code subject-coupling} (FR-008).
     */
    String name();

    /**
     * The total order. See T1–T8 above; {@code 0} is returned only for candidates with equal
     * artifact ids.
     */
    int compare(TieBreakCandidate a, TieBreakCandidate b);

    /**
     * This rule as a {@link Comparator}. Because {@code Candidate implements TieBreakCandidate}, a
     * {@code Comparator<TieBreakCandidate>} is a {@code Comparator<? super Candidate>} and both
     * bounded selections can sort with it while {@code Candidate} stays private.
     */
    default Comparator<TieBreakCandidate> comparator() {
        return this::compare;
    }
}
