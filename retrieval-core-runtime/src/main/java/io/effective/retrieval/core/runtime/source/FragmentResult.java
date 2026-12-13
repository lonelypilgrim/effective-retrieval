package io.effective.retrieval.core.runtime.source;

import io.effective.retrieval.core.api.model.Diagnostic;
import java.util.List;

/**
 * Feature 149: the result of a {@link SourceFragmentService} call (FR-007 response shape).
 *
 * <p>On success, {@code content} is non-null, {@code diagnostics} may include WARNs (e.g.
 * {@code fragment.range_out_of_bounds}), and {@code note} is always present.
 *
 * <p>On error, {@code content} is {@code null} and {@code diagnostics} contains one ERROR code from
 * {@code FragmentDiagnosticCodes.*}.
 *
 * @param artifactId   the resolved artifact ID
 * @param generationId the generation ID from the artifact (provenance)
 * @param path         project-root-relative path of the source file (null on error)
 * @param lineStart    actual 1-based start line returned (post-context, post-clamp; null on error)
 * @param lineEnd      actual 1-based end line returned (post-context, post-clamp; null on error)
 * @param evidenceIndex the 0-based index of the evidence entry used (null on error)
 * @param content      the {@code \n}-joined source lines (null on error)
 * @param truncated    true iff any content was truncated (per-line or response budget)
 * @param note         always-present provenance note on success; null on error
 * @param diagnostics  bounded list of coded diagnostics (WARNs on success; ERRORs on failure)
 * @since 149
 */
public record FragmentResult(
        String artifactId,
        String generationId,
        String path,
        Integer lineStart,
        Integer lineEnd,
        Integer evidenceIndex,
        String content,
        boolean truncated,
        String note,
        List<Diagnostic> diagnostics
) {
}
