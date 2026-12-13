package io.effective.retrieval.core.runtime.validate;

import java.util.Comparator;
import java.util.List;

/**
 * Feature 151 — one contract-breakage finding (FR-005). 1:1 with a reached dependent (or a collision probe
 * result). Carries the {@code domain} (FR-005 string), the {@code severity} band (FR-006 matrix), the
 * underlying link {@code confidence}, the dependent ref, the {@code linkType}, the {@code via} hop path (when
 * reached indirectly, e.g. {@code ["configured_as:spring.bean:conceptService"]}), the {@code evidence} at the
 * CONTRACT-DECLARATION (edit) site (gate-2 I-C), a {@code note} (the C2 per-cell reasoning), and a per-domain
 * {@code remediation} string.
 *
 * <p>Deterministic total order (FR-005): severity desc, then confidence, then {@code dependentId}.
 */
public record Finding(
        String domain,
        Severity severity,
        String confidence,
        String dependentId,
        String dependentKind,
        String linkType,
        List<String> via,
        Evidence evidence,
        String note,
        String remediation
) {
    public Finding {
        via = via == null ? List.of() : List.copyOf(via);
    }

    /**
     * The contract-declaration (edit) site for the broken contract (gate-2 I-C). {@code sourcePath} +
     * 1-based {@code lineStart}/{@code lineEnd} (end may be null). A dependent reached without evidence has
     * a {@code null} {@link Evidence} on the {@link Finding} and is recorded in
     * {@link ValidationResult#missingEvidence()}.
     */
    public record Evidence(String sourcePath, Integer lineStart, Integer lineEnd) {
    }

    private static int severityRank(Severity s) {
        // BREAKING first (desc), then REVIEW, then SAFE.
        return s == null ? 99 : (Severity.BREAKING.ordinal() - s.ordinal());
    }

    /** EXACT/MANUAL 0, INFERRED 1, anything else 2; also ranks 493's type-reference link choice. */
    static int confidenceRank(String c) {
        return switch (c == null ? "" : c) {
            case "EXACT", "MANUAL" -> 0;
            case "INFERRED" -> 1;
            default -> 2; // HEURISTIC / unknown
        };
    }

    /** The deterministic total order: severity desc, then confidence, then dependentId (FR-005). */
    public static final Comparator<Finding> ORDER =
            Comparator.<Finding>comparingInt(f -> severityRank(f.severity()))
                    .thenComparingInt(f -> confidenceRank(f.confidence()))
                    .thenComparing(f -> f.dependentId() == null ? "" : f.dependentId());
}
