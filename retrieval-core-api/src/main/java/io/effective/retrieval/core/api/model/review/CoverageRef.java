package io.effective.retrieval.core.api.model.review;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import java.util.List;

/**
 * Feature 212 (RC1a): one covering test in a {@link CoverageSection}.
 *
 * <p>Feature 334 added {@link #evidenceKind}. Without it this record could not say HOW a test covers the
 * subject — whether it reaches the code or merely shares its name — even though the coverage read model had
 * already established that per entry. The assembler then re-sorted by confidence alone, and since naming-only
 * entries are always {@code HEURISTIC} and call-evidence entries may be, a name match could outrank and
 * survive over a test that actually calls the code.
 *
 * @param artifactId   test stable ID
 * @param kind         test kind (namespaced)
 * @param evidenceKind {@link #CALL_EVIDENCE} or {@link #NAMING_ONLY} — how this test covers the subject
 * @param confidence   the coverage-edge confidence
 * @param evidence     {@code file:line} evidence
 */
public record CoverageRef(
        String artifactId,
        String kind,
        String evidenceKind,
        Confidence confidence,
        List<Evidence> evidence) {

    /** The test body reaches the subject through a persisted call edge (or the sibling join). */
    public static final String CALL_EVIDENCE = "call-evidence";

    /** The test only matches the subject by name — a lead, not verification. */
    public static final String NAMING_ONLY = "naming-only";

    public CoverageRef {
        artifactId = artifactId == null ? "" : artifactId.trim();
        kind = kind == null ? "" : kind.trim();
        // Default to the WEAKER claim: a construction path that forgets the evidence kind must not
        // silently mint a call-evidence claim it has no basis for.
        evidenceKind = CALL_EVIDENCE.equals(evidenceKind) ? CALL_EVIDENCE : NAMING_ONLY;
        confidence = confidence == null ? Confidence.HEURISTIC : confidence;
        evidence = List.copyOf(evidence == null ? List.of() : evidence);
    }

    /** True when a test actually reaches the subject — the distinction the packet's budget now respects. */
    public boolean callEvidence() {
        return CALL_EVIDENCE.equals(evidenceKind);
    }
}
