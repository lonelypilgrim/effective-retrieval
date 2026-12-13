package io.effective.retrieval.core.runtime.explain;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.util.ArrayList;
import java.util.List;

/**
 * Feature 254 — the SINGLE shared bare-id → ordered candidate-id helper (R5). Used by BOTH
 * {@link TraverseWhyNotClassifier} (rules 1/2/4 resolution + recovery) and
 * {@code ExplainRelatedFormatter} (FR-005 message enrichment) so the FR-002 delimiter and FR-004
 * order can never diverge between the two surfaces.
 *
 * <p><b>Match key (single authoritative rule, data-model.md):</b> all node ids are
 * {@code kind:}-prefixed and consumed verbatim. A request id is "bare" iff it has no {@code (}. A
 * snapshot node is a candidate iff its FULL id (incl. {@code kind:} prefix) truncated at its first
 * {@code (} string-equals the FULL bare request id — comparison is on the full id on both sides,
 * inner-class {@code $} / member {@code #} verbatim, never a {@code .}/{@code #} split. Returned
 * candidate ids are the full {@code kind:}-prefixed node ids, sorted ascending Unicode code-point.
 */
public final class CandidateEnumerator {

    private CandidateEnumerator() {
    }

    public static List<String> candidates(GraphSnapshot snapshot, String bareId) {
        if (snapshot == null || bareId == null || bareId.isBlank()) {
            return List.of();
        }
        // A request id is "bare" iff it carries no '(' (no parameter signature). Only a bare id has
        // candidates — a fully-signature-qualified id either exists outright or simply does not match.
        if (bareId.indexOf('(') >= 0) {
            return List.of();
        }
        List<String> matches = new ArrayList<>();
        for (Artifact artifact : snapshot.artifacts()) {
            String id = artifact.id();
            int paren = id.indexOf('(');
            // Candidate iff the FULL node id truncated at its first '(' string-equals the FULL bare id.
            // '$'/'#' are part of the id and compared verbatim (no '.'/'#' split).
            String prefix = paren < 0 ? id : id.substring(0, paren);
            if (prefix.equals(bareId)) {
                matches.add(id);
            }
        }
        // FR-004: ascending Unicode code-point order of the full id string.
        matches.sort(null);
        return List.copyOf(matches);
    }
}
