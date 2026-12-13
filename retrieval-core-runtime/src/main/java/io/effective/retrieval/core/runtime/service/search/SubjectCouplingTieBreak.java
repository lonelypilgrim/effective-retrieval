package io.effective.retrieval.core.runtime.service.search;

/**
 * Feature 311 (FR-005), the shipped default when expansion is on:
 * {@code score desc → couplingDegree desc → declaredFollow first → artifactId asc}. Feature 528 added the third step.
 *
 * <p><b>The rule was pre-registered before any measurement and the rationale is a-priori</b>, which
 * matters more than usual here: choosing an ordering because it happened to surface a particular
 * eval row's ground truth is fitting to the instrument, and this repository's score-blindness rule
 * (FR-026) forbids it. The argument, recorded before the first scorecard existed:
 *
 * <ul>
 *   <li><b>It answers the question actually asked.</b> A caller that touches six distinct members of
 *       the subject is more strongly bound to it than one that calls a single utility method once,
 *       so it is the better answer to "who calls this".</li>
 *   <li><b>It is query-relative, not a popularity prior.</b> The degree is counted over the seeds
 *       <i>this query</i> produced. The obvious alternative — the candidate's own global in-degree —
 *       would rank by how widely used the caller is in the corpus, which has nothing to do with the
 *       subject the user named, and would return the corpus's most-called classes for every query.</li>
 *   <li><b>The signal already exists and is thrown away.</b> Today's multi-seed merge collapses a
 *       candidate reached from several seeds into one row and discards the count.</li>
 *   <li><b>It follows an established precedent one stage upstream.</b> Feature 309's
 *       {@code SubjectMemberSeedExpander} already orders a bounded selection — a subject's declared
 *       members — by in-scope reverse degree with the identifier last. Degree-based tie-breaking is
 *       not new here; it had simply never been applied to the <i>neighbour</i> selections.</li>
 * </ul>
 *
 * <p><b>Degeneracy is a property, not a branch.</b> When every candidate has coupling degree 1 and
 * none is a declared appendix follow — the common case for a lexical seed — the middle components are
 * constant and the order falls through to the identifier, reproducing {@link AlphabeticalTieBreak}
 * exactly. There is deliberately no
 * {@code if} implementing that; it falls out of the comparator chain, which is why it is asserted as
 * a test rather than written as a code path.
 *
 * <p><b>T3 is preserved.</b> Score still dominates: a strictly higher-scoring candidate always wins,
 * whatever the coupling degrees are. This breaks ties; it does not re-rank across them.
 *
 * <p><b>Feature 528: a declared follow wins a full tie.</b> At equal score and equal coupling degree, a candidate
 * reached through a link a plugin declared as an appendix follow ranks ahead of one reached through any other link.
 * Before it, the identifier decided, so the id's kind prefix did: every {@code jaxrs.endpoint:} row lost to every
 * {@code java.} row, and on a full page (310's ten-row budget) an interface-declared endpoint never reached the page
 * against tied {@code calls} rows (feature 527's syncope misses). A declaration states that the search should show the
 * link's source beside its target; the identifier states nothing. The step sits after coupling, so 311's measured
 * signal still decides first, and before the identifier, which stays the final, total component (T1, T4). With no
 * declared candidate the step is constant and the order is exactly 311's.
 */
public final class SubjectCouplingTieBreak implements TieBreakRule {

    /** The registry key. Pinned by FR-008 so the surfaces, the diagnostic and the goldens agree. */
    public static final String NAME = "subject-coupling";

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public int compare(TieBreakCandidate a, TieBreakCandidate b) {
        int byScore = Double.compare(b.score(), a.score()); // T3: score DESC dominates
        if (byScore != 0) {
            return byScore;
        }
        int byCoupling = Integer.compare(b.couplingDegree(), a.couplingDegree()); // coupling DESC
        if (byCoupling != 0) {
            return byCoupling;
        }
        int byDeclared = Boolean.compare(b.declaredFollow(), a.declaredFollow()); // 528: declared follow first
        if (byDeclared != 0) {
            return byDeclared;
        }
        return a.artifactId().compareTo(b.artifactId()); // T4: identifier ASC, and T1's totality
    }

    @Override
    public String toString() {
        return NAME;
    }
}
