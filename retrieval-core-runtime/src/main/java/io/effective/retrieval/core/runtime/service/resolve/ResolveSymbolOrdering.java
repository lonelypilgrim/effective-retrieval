package io.effective.retrieval.core.runtime.service.resolve;

import io.effective.retrieval.index.lucene.ResolveCandidate;
import io.effective.retrieval.index.lucene.ResolveMatchStrength;
import java.util.Comparator;

/** Feature 292 (FR-009) — deterministic ordering oracle for competing candidates. */
final class ResolveSymbolOrdering {

    static final Comparator<ResolveCandidate> CANDIDATE_ORDER = Comparator
            .comparing(ResolveCandidate::matchStrength, Comparator.naturalOrder())
            .thenComparing(c -> blankToNull(c.qualifiedName()), Comparator.nullsLast(String::compareTo))
            .thenComparing(ResolveCandidate::id);

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private ResolveSymbolOrdering() {
    }
}
