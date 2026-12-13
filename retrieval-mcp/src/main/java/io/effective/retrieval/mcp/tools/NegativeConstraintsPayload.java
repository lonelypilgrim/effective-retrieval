package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.api.model.structure.NegativeConstraintsView;
import io.effective.retrieval.core.runtime.negative.ConstraintEvidence;
import io.effective.retrieval.core.runtime.negative.NegativeConstraint;
import io.effective.retrieval.core.runtime.negative.NegativeConstraintsBlock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 166 (FR-014) — the ONE shared {@code negativeConstraints} JSON payload mapping, emitted identically
 * by BOTH MCP tools ({@code assemble_fix_context}, {@code describe_artifact_structure}). Returns {@code null}
 * when the block is absent (a non-resolving subject), so the caller OMITS the field (FR-017). The CLI renders
 * the same record via {@code NegativeConstraintsRenderer} for MCP↔CLI parity (SC-003).
 */
public final class NegativeConstraintsPayload {

    private NegativeConstraintsPayload() {
    }

    /** Map the block to its JSON payload, or {@code null} when the block is absent. */
    public static Map<String, Object> toPayload(NegativeConstraintsBlock block) {
        if (block == null) {
            return null;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("clean", block.clean());
        List<Map<String, Object>> constraints = new ArrayList<>();
        for (NegativeConstraint constraint : block.constraints()) {
            constraints.add(constraintPayload(constraint));
        }
        out.put("constraints", constraints);
        out.put("truncated", block.truncated());
        out.put("omittedCount", block.omittedCount());
        out.put("followupHandle", block.followupHandle());
        out.put("configWarnings", block.configWarnings());
        return out;
    }

    private static Map<String, Object> constraintPayload(NegativeConstraint constraint) {
        List<Map<String, Object>> evidence = new ArrayList<>();
        for (ConstraintEvidence row : constraint.evidence()) {
            evidence.add(evidenceRow(row.type(), row.id(), row.file(), row.line(), row.detail()));
        }
        return constraintMap(constraint.code(), constraint.severity().name(), constraint.reason(),
                constraint.confidence().name(), evidence, constraint.evidenceTruncated(),
                constraint.evidenceOmittedCount());
    }

    /**
     * Feature 166 (I-2) — map the core-api {@link NegativeConstraintsView} (the describe-surface projection)
     * through the SAME mapper, so {@code describe_artifact_structure} and {@code assemble_fix_context} emit a
     * byte-identical {@code negativeConstraints} shape (SC-003). Returns {@code null} when the view is absent.
     */
    public static Map<String, Object> toPayload(NegativeConstraintsView view) {
        if (view == null) {
            return null;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("clean", view.clean());
        List<Map<String, Object>> constraints = new ArrayList<>();
        for (NegativeConstraintsView.Constraint constraint : view.constraints()) {
            List<Map<String, Object>> evidence = new ArrayList<>();
            for (NegativeConstraintsView.Evidence row : constraint.evidence()) {
                evidence.add(evidenceRow(row.type(), row.id(), row.file(), row.line(), row.detail()));
            }
            constraints.add(constraintMap(constraint.code(), constraint.severity(), constraint.reason(),
                    constraint.confidence(), evidence, constraint.evidenceTruncated(),
                    constraint.evidenceOmittedCount()));
        }
        out.put("constraints", constraints);
        out.put("truncated", view.truncated());
        out.put("omittedCount", view.omittedCount());
        out.put("followupHandle", view.followupHandle());
        out.put("configWarnings", view.configWarnings());
        return out;
    }

    /** The ONE constraint-map shape (key order) shared by the block and view mappers. */
    private static Map<String, Object> constraintMap(String code, String severity, String reason,
            String confidence, List<Map<String, Object>> evidence, boolean evidenceTruncated,
            int evidenceOmittedCount) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("code", code);
        out.put("severity", severity);
        out.put("reason", reason);
        out.put("confidence", confidence);
        out.put("evidence", evidence);
        out.put("evidenceTruncated", evidenceTruncated);
        out.put("evidenceOmittedCount", evidenceOmittedCount);
        return out;
    }

    /** The ONE evidence-row shape; a null {@code detail} is OMITTED (identical across both surfaces). */
    private static Map<String, Object> evidenceRow(String type, String id, String file, Integer line,
            String detail) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("type", type);
        e.put("id", id);
        e.put("file", file);
        e.put("line", line);
        if (detail != null) {
            e.put("detail", detail);
        }
        return e;
    }
}
