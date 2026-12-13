package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.ChainDiagnosticCodes;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.RetrievalStatus;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Feature 533 (research D2, FR-008, FR-008a): why a generation is degraded, read from its status.
 *
 * <p>Nothing is stored. Every path that makes a generation {@code PARTIAL} or {@code INVALID} at HEAD already puts its
 * causing diagnostic on the status, so the causes are those diagnostics' codes, in the order they first appear. A
 * degraded status carrying none of them lists {@link IndexDiagnosticCodes#DEGRADED_CAUSE_UNRECORDED}, so the list is
 * never empty when the state is degraded. Any other freshness has no causes, even if a leftover cause code is still
 * on its diagnostics.
 */
public final class DegradationCauses {

    /** The codes that make a generation PARTIAL or INVALID. */
    static final Set<String> CAUSE_CODES = Set.of(
            IndexDiagnosticCodes.ARTIFACT_EXTRACTION_INCOMPLETE,
            IndexDiagnosticCodes.IMPLAUSIBLE_HISTOGRAM,
            ChainDiagnosticCodes.GENERATION_DRIFT,
            "index.partial_index",
            IndexDiagnosticCodes.COVERAGE_VIOLATION,
            IndexDiagnosticCodes.CENSUS_MISSING);

    private DegradationCauses() {
    }

    /** True for the two freshness values this feature calls degraded. */
    public static boolean isDegraded(String freshness) {
        return "PARTIAL".equals(freshness) || "INVALID".equals(freshness);
    }

    /** The cause codes of a degraded status, in order of first appearance; empty unless degraded. */
    public static List<String> of(RetrievalStatus status) {
        if (status == null || !isDegraded(status.freshness())) {
            return List.of();
        }
        Set<String> causes = new LinkedHashSet<>();
        for (Diagnostic diagnostic : status.diagnostics() == null ? List.<Diagnostic>of() : status.diagnostics()) {
            if (diagnostic != null && CAUSE_CODES.contains(diagnostic.code())) {
                causes.add(diagnostic.code());
            }
        }
        return causes.isEmpty() ? List.of(IndexDiagnosticCodes.DEGRADED_CAUSE_UNRECORDED) : List.copyOf(causes);
    }
}
