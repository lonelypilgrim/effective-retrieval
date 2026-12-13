package io.effective.retrieval.core.api.model.review;

/**
 * Feature 212 (RC1a): the per-target role-selected sections inside the {@link DeterministicZone}. Each
 * section is nullable — present only when the role's {@code include} requested it.
 *
 * @param artifactId   the resolved subject
 * @param structure    structure section (when {@code structure} included), else {@code null}
 * @param neighborhood neighborhood section (when included), else {@code null}
 * @param impact       reverse-impact section (when included; code-reviewer), else {@code null}
 * @param coverage     coverage section (when included), else {@code null}
 * @param smells       smells section (when included; graceful-empty), else {@code null}
 * @param architecture architecture facts section (when included; architecture-reviewer, feature 214), else
 *                     {@code null}
 */
public record TargetReview(
        String artifactId,
        StructureRef structure,
        NeighborhoodSection neighborhood,
        ImpactSection impact,
        CoverageSection coverage,
        SmellsSection smells,
        ArchitectureSection architecture) {
    public TargetReview {
        artifactId = artifactId == null ? "" : artifactId.trim();
    }

    /** Back-compat 6-arg constructor (no architecture section; code-reviewer / test-reviewer). */
    public TargetReview(String artifactId, StructureRef structure, NeighborhoodSection neighborhood,
                        ImpactSection impact, CoverageSection coverage, SmellsSection smells) {
        this(artifactId, structure, neighborhood, impact, coverage, smells, null);
    }
}
