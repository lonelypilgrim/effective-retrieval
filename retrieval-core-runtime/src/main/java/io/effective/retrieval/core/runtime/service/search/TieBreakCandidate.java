package io.effective.retrieval.core.runtime.service.search;

/**
 * Feature 311 (data-model.md): the narrow view a {@link TieBreakRule} sees of a candidate neighbour.
 *
 * <p>Deliberately three accessors. {@code GraphExpansionReranker.Candidate} carries provenance — the
 * seed it came from, the link type, the edge confidence, the hop distance — that the ordering
 * contract has no business reading, and widening that private type into a public one so a comparator
 * could be plugged in would turn an internal detail into an ABI. A rule that could read provenance
 * would eventually order by it, and nothing in {@code contracts/tie-break-rule.md} T1–T8 would catch
 * that.
 *
 * <p>The second reason is testability: every rule is exercisable against plain stubs of this
 * interface with no graph fixture at all, which is what makes the T1/T2/T5 property assertions
 * (totality, transitivity, permutation invariance) cheap enough to run over a thousand generated
 * candidates.
 *
 * <p>Feature 528 added a fourth, {@link #declaredFollow()}: one bit derived from the candidate's own link and the
 * registry's accepted appendix follows, not the link type itself, so the rule still cannot order by provenance it was
 * not given. It defaults to {@code false}, so a rule written against the three original accessors compiles and orders
 * exactly as before.
 */
public interface TieBreakCandidate {

    /**
     * The candidate's existing score — {@code seed score × edge confidence}, unmodified.
     *
     * <p>Feature 311 FR-006: a rule orders by this, never modifies it. The coupling degree is an
     * ordering component and is never blended into the score; no claim that the two share a scale
     * has ever been established.
     */
    double score();

    /**
     * Feature 311 FR-002: the number of distinct {@code (seedArtifactId, linkType, candidateArtifactId)}
     * triples reaching this candidate from the seeds walked for THIS request.
     *
     * <p>Counts triples, not edge instances (FR-004): a caller invoking one method from five call
     * sites contributes 1; the same caller reaching six different member seeds contributes 6; a
     * caller that both {@code calls} and {@code injects} one seed contributes 2. The signal is how
     * much of the subject's surface the caller touches.
     *
     * <p>Request-scoped and never persisted. It is <b>not</b> comparable across requests — it counts
     * edges from this query's seeds, so the same artifact has different degrees under different
     * queries.
     */
    int couplingDegree();

    /** The candidate's stable artifact id — the final component of every rule's order (T4). */
    String artifactId();

    /**
     * Feature 528 (FR-002): whether the link that reached this candidate is an appendix follow a plugin declared and the
     * registry accepted (feature 526's {@code appendixFollows()}). It is the link the candidate's served explanation
     * names. The frozen scope and the semantic-group tier types are not declared follows. A candidate with no such
     * provenance is not one, which is this default. Internal to ranking: no served row carries it (FR-005).
     */
    default boolean declaredFollow() {
        return false;
    }
}
