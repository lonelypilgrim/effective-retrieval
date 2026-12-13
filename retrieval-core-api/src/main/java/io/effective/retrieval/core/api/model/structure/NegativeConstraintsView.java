package io.effective.retrieval.core.api.model.structure;

import java.util.List;

/**
 * Feature 166 — the core-api projection of the core-runtime {@code NegativeConstraintsBlock}, embedded in
 * {@link ArtifactStructure} so {@code describe_artifact_structure} can carry the block without core-api
 * depending on core-runtime. The runtime service maps its block into this view; the MCP/CLI surfaces render
 * it. ABSENT (the field is null) when the subject did not resolve (FR-017).
 *
 * @param clean          true iff {@code constraints} empty AND not truncated (FR-011)
 * @param constraints    deterministically ordered, capped at 50 (FR-012/FR-013)
 * @param truncated      true when constraints were omitted by the cap
 * @param omittedCount   omitted CONSTRAINTS only (never evidence rows; R7/I4)
 * @param followupHandle deterministic resume handle; null when not truncated
 * @param configWarnings CLOSED config-diagnostic codes; empty on valid/absent config
 */
public record NegativeConstraintsView(
        boolean clean,
        List<Constraint> constraints,
        boolean truncated,
        int omittedCount,
        String followupHandle,
        List<String> configWarnings
) {

    public NegativeConstraintsView {
        constraints = constraints == null ? List.of() : List.copyOf(constraints);
        configWarnings = configWarnings == null ? List.of() : List.copyOf(configWarnings);
    }

    /**
     * One hazard.
     *
     * @param code                 namespaced rule code
     * @param severity             {@code DO_NOT} | {@code ADVISORY}
     * @param reason               human, non-empty explanation
     * @param confidence           {@code EXACT}|{@code MANUAL}|{@code INFERRED}|{@code HEURISTIC}
     * @param evidence             sorted, capped supporting facts
     * @param evidenceTruncated    true when evidence rows were omitted by the per-constraint cap
     * @param evidenceOmittedCount omitted evidence rows for THIS constraint
     */
    public record Constraint(
            String code,
            String severity,
            String reason,
            String confidence,
            List<Evidence> evidence,
            boolean evidenceTruncated,
            int evidenceOmittedCount
    ) {
        public Constraint {
            evidence = evidence == null ? List.of() : List.copyOf(evidence);
        }
    }

    /**
     * One supporting fact.
     *
     * @param type   artifact/link kind
     * @param id     stable artifact/link id
     * @param file   source path, or null
     * @param line   1-based source line, or null
     * @param detail optional short note, or null
     */
    public record Evidence(
            String type,
            String id,
            String file,
            Integer line,
            String detail
    ) {
    }
}
