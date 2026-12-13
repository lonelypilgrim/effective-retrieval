package io.effective.retrieval.core.api.model.review;

import java.util.Objects;

/**
 * Feature 212 (RC1a): a stable, namespaced diagnostic on a {@link ReviewMeta}.
 *
 * <p>Stable codes introduced by RC1: {@code role.not_available}, {@code smells.detector_unavailable},
 * {@code target.ambiguous}, {@code target.unresolved}, {@code execution.degraded_packet_only},
 * {@code targets.empty}, {@code freshness.not_indexed}, {@code freshness.stale}.
 *
 * @param code     stable, namespaced code
 * @param message  actionable human message
 * @param severity {@code info} | {@code warning} | {@code error}
 */
public record ReviewDiagnostic(String code, String message, String severity) {

    /** Severity: informational. */
    public static final String INFO = "info";
    /** Severity: warning. */
    public static final String WARNING = "warning";
    /** Severity: error. */
    public static final String ERROR = "error";

    public ReviewDiagnostic {
        code = Objects.requireNonNull(code, "code").trim();
        message = message == null ? "" : message.trim();
        severity = severity == null || severity.isBlank() ? INFO : severity.trim();
    }

    public static ReviewDiagnostic info(String code, String message) {
        return new ReviewDiagnostic(code, message, INFO);
    }

    public static ReviewDiagnostic warning(String code, String message) {
        return new ReviewDiagnostic(code, message, WARNING);
    }

    public static ReviewDiagnostic error(String code, String message) {
        return new ReviewDiagnostic(code, message, ERROR);
    }
}
