package io.effective.retrieval.core.api.model.claims;

import java.util.List;
import java.util.Objects;

/**
 * Feature 321: the outcome of evaluating one {@link FactClaim}.
 *
 * <p>Self-describing by design: the claim is echoed, so a result read in isolation still says what
 * was asked. {@link #posture} is present <strong>iff</strong> the verdict is
 * {@link ClaimVerdict#NOT_IN_GRAPH} — that invariant is enforced here rather than left to callers,
 * because a negative without its posture is exactly the un-interpretable answer this feature exists
 * to prevent.
 *
 * <p><strong>{@code witnesses} and {@code evidence} are different things</strong>, and conflating
 * them is what forced this field to exist. A witness is <em>what</em> made the verdict — the offending
 * dependency FQN, the module cycle path, the matched architectural role. Evidence is <em>where to
 * look</em> — a path and a line range. Feature 215's {@code ClaimCheck.evidence} is a witness list in
 * everything but name, which is why the legacy adapter maps witnesses (not evidence) onto it and
 * byte-identity falls out for free.
 *
 * @param claim     the echoed input claim
 * @param verdict   exactly one of six outcomes
 * @param posture   present iff {@code verdict == NOT_IN_GRAPH} (FR-013)
 * @param witnesses semantic tokens that produced the verdict; may be empty
 * @param evidence  1..3 items, never empty (FR-023)
 * @param reason   a deterministic template; never free generation
 * @param subject  the subject reference with its resolution disclosure
 * @param object   the object reference with its disclosure, or null
 * @param witnessPath feature 496 (FR-001): the hops of the shortest path that confirmed a {@code reaches}; null
 *                    (absent) on every other result, empty on a self-reach
 * @param candidates  feature 496 (FR-007): up to 3 real artifacts nearest to the reference that failed; empty
 *                    (absent) unless the verdict is subject-not-found
 */
public record ClaimResult(
        FactClaim claim,
        ClaimVerdict verdict,
        NegativeClaimPosture posture,
        List<String> witnesses,
        List<ClaimEvidence> evidence,
        String reason,
        ClaimReference subject,
        ClaimReference object,
        List<WitnessHop> witnessPath,
        List<ClaimCandidate> candidates
) {

    /**
     * The pre-496 shape: no path, no candidates. Every evaluator site and test that predates the feature builds
     * results this way, so their bytes and equality are unchanged (FR-003).
     */
    public ClaimResult(FactClaim claim, ClaimVerdict verdict, NegativeClaimPosture posture, List<String> witnesses,
                       List<ClaimEvidence> evidence, String reason, ClaimReference subject, ClaimReference object) {
        this(claim, verdict, posture, witnesses, evidence, reason, subject, object, null, List.of());
    }

    public ClaimResult {
        Objects.requireNonNull(claim, "claim");
        Objects.requireNonNull(verdict, "verdict");
        Objects.requireNonNull(subject, "subject");
        reason = reason == null ? "" : reason;
        witnesses = List.copyOf(witnesses == null ? List.of() : witnesses);
        evidence = List.copyOf(evidence == null ? List.of() : evidence);
        if (evidence.isEmpty()) {
            throw new IllegalArgumentException(
                    "FR-023: every verdict carries 1..3 evidence items; use ClaimEvidence.structural(...) "
                            + "when there is no source line. An empty list is indistinguishable from a bug.");
        }
        if (evidence.size() > FactClaim.MAX_EVIDENCE_PER_RESULT) {
            throw new IllegalArgumentException("FR-023: at most "
                    + FactClaim.MAX_EVIDENCE_PER_RESULT + " evidence items (was " + evidence.size() + ")");
        }
        if (verdict.requiresPosture() && posture == null) {
            throw new IllegalArgumentException(
                    "FR-013: " + verdict.token() + " must carry a negative-claim posture");
        }
        if (!verdict.requiresPosture() && posture != null) {
            throw new IllegalArgumentException(
                    "FR-013: posture is only meaningful on " + ClaimVerdict.NOT_IN_GRAPH.token()
                            + ", not on " + verdict.token());
        }
        if (witnessPath != null) {
            if (verdict != ClaimVerdict.CONFIRMED || claim.predicate() != ClaimPredicate.REACHES) {
                throw new IllegalArgumentException("496 FR-001: witnessPath is only carried by a confirmed reaches, not "
                        + verdict.token() + " " + claim.predicate().token());
            }
            witnessPath = List.copyOf(witnessPath);
            if (witnessPath.size() > FactClaim.MAX_HOPS_CEILING) {
                throw new IllegalArgumentException("496 FR-011: witnessPath has at most " + FactClaim.MAX_HOPS_CEILING
                        + " hops (was " + witnessPath.size() + ")");
            }
        }
        candidates = List.copyOf(candidates == null ? List.of() : candidates);
        if (!candidates.isEmpty()) {
            if (verdict != ClaimVerdict.SUBJECT_NOT_FOUND) {
                throw new IllegalArgumentException("496 FR-007: candidates are only carried by "
                        + ClaimVerdict.SUBJECT_NOT_FOUND.token() + ", not " + verdict.token());
            }
            if (candidates.size() > FactClaim.MAX_CANDIDATES) {
                throw new IllegalArgumentException("496 FR-007: at most " + FactClaim.MAX_CANDIDATES
                        + " candidates (was " + candidates.size() + ")");
            }
            java.util.Set<String> ids = new java.util.HashSet<>();
            for (ClaimCandidate c : candidates) {
                if (!ids.add(c.id())) {
                    throw new IllegalArgumentException("496 FR-008: candidate ids are distinct (" + c.id() + " repeats)");
                }
            }
        }
    }

    /** This result with {@code path} as its witness path (feature 496, FR-001). */
    public ClaimResult withWitnessPath(List<WitnessHop> path) {
        return new ClaimResult(claim, verdict, posture, witnesses, evidence, reason, subject, object, path,
                candidates);
    }

    /** This result with {@code nearest} as its candidates (feature 496, FR-007); null or empty means none. */
    public ClaimResult withCandidates(List<ClaimCandidate> nearest) {
        return new ClaimResult(claim, verdict, posture, witnesses, evidence, reason, subject, object, witnessPath,
                nearest);
    }
}
