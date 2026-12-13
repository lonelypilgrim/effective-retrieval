package io.effective.retrieval.core.api.model.structure;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import java.util.List;

/**
 * Bounded response envelope for {@code describe_artifact_structure} (Feature 058).
 * Composed on demand from the graph snapshot — no stored field, no schema change.
 *
 * <p>{@code artifact} is null only for the not-found case (the response still
 * carries the diagnostic). {@code responseConfidence} is the single-value
 * {@link Confidence} enum: {@code EXACT} when a rich provider produced complete
 * sections with no truncation/fallback; {@code INFERRED} when generic fallback,
 * a provider error, or truncation applied.
 */
public record ArtifactStructure(
        String generation,
        ArtifactIdentity artifact,
        List<StructureSection> sections,
        List<StructureRelationship> relationships,
        List<Evidence> evidence,
        List<Diagnostic> diagnostics,
        List<StructureTruncation> truncation,
        List<StructureFollowup> followupHandles,
        Confidence responseConfidence,
        NegativeConstraintsView negativeConstraints,
        UncertaintyView uncertainty,
        RelationshipSummary relationshipSummary
) {
    public ArtifactStructure {
        sections = sections == null ? List.of() : List.copyOf(sections);
        relationships = relationships == null ? List.of() : List.copyOf(relationships);
        evidence = evidence == null ? List.of() : List.copyOf(evidence);
        diagnostics = diagnostics == null ? List.of() : List.copyOf(diagnostics);
        truncation = truncation == null ? List.of() : List.copyOf(truncation);
        followupHandles = followupHandles == null ? List.of() : List.copyOf(followupHandles);
    }

    /**
     * Feature 230 — back-compat 11-arg constructor (no {@code relationshipSummary}). The additive summary
     * defaults to {@code null} (absent / not-yet-attached); existing positional construction is unchanged.
     */
    public ArtifactStructure(String generation, ArtifactIdentity artifact, List<StructureSection> sections,
                             List<StructureRelationship> relationships, List<Evidence> evidence,
                             List<Diagnostic> diagnostics, List<StructureTruncation> truncation,
                             List<StructureFollowup> followupHandles, Confidence responseConfidence,
                             NegativeConstraintsView negativeConstraints, UncertaintyView uncertainty) {
        this(generation, artifact, sections, relationships, evidence, diagnostics, truncation, followupHandles,
                responseConfidence, negativeConstraints, uncertainty, null);
    }

    /**
     * Feature 166 — back-compat 9-arg constructor (no {@code negativeConstraints} block). Used by callers that
     * do not compose the block (e.g. the not-found path, or pre-166 test fixtures); the field defaults to
     * {@code null} so the additive field is OMITTED from serialization (FR-017 absence).
     */
    public ArtifactStructure(String generation, ArtifactIdentity artifact, List<StructureSection> sections,
                             List<StructureRelationship> relationships, List<Evidence> evidence,
                             List<Diagnostic> diagnostics, List<StructureTruncation> truncation,
                             List<StructureFollowup> followupHandles, Confidence responseConfidence) {
        this(generation, artifact, sections, relationships, evidence, diagnostics, truncation, followupHandles,
                responseConfidence, null, null, null);
    }

    /** Feature 166 — return a copy with the {@code negativeConstraints} block attached (resolved-subject only). */
    public ArtifactStructure withNegativeConstraints(NegativeConstraintsView block) {
        return new ArtifactStructure(generation, artifact, sections, relationships, evidence, diagnostics,
                truncation, followupHandles, responseConfidence, block, uncertainty, relationshipSummary);
    }

    /** Feature 167 — return a copy with the {@code uncertainty} block attached (resolved-subject only). */
    public ArtifactStructure withUncertainty(UncertaintyView block) {
        return new ArtifactStructure(generation, artifact, sections, relationships, evidence, diagnostics,
                truncation, followupHandles, responseConfidence, negativeConstraints, block,
                relationshipSummary);
    }

    /**
     * Feature 230 (I4 / FR-019) — return a copy with the additive {@link RelationshipSummary} attached LATE
     * (after {@code enforceResponseSize}, mirroring {@link #withUncertainty}) so it reflects the FULL pre-cap
     * relationship set yet survives the byte-ceiling trim. {@code null} leaves it absent (empty-parity).
     */
    public ArtifactStructure withRelationshipSummary(RelationshipSummary block) {
        return new ArtifactStructure(generation, artifact, sections, relationships, evidence, diagnostics,
                truncation, followupHandles, responseConfidence, negativeConstraints, uncertainty, block);
    }
}
