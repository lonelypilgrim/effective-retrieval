package io.effective.retrieval.core.api.model.review;

import java.util.List;

/**
 * Feature 212 (RC1a): the deterministic zone of a {@link ReviewPacket}. Byte-reproducible for a fixed
 * {@code (generation, role, targets, controls)} (FR-010).
 *
 * @param provenance always {@code "deterministic"}
 * @param producedBy generation key (e.g. {@code generation-<graphGenerationId>})
 * @param targets    one {@link TargetReview} per resolved target
 * @param followUp   bounded tool handles for navigation
 * @param claimChecks zone-level deterministic claim fact-checks (architecture-reviewer, feature 215); empty
 *                    for other roles
 */
public record DeterministicZone(
        String provenance,
        String producedBy,
        List<TargetReview> targets,
        List<FollowUp> followUp,
        List<ClaimCheck> claimChecks) {

    /** The fixed provenance marker. */
    public static final String PROVENANCE = "deterministic";

    public DeterministicZone {
        provenance = provenance == null || provenance.isBlank() ? PROVENANCE : provenance.trim();
        producedBy = producedBy == null ? "" : producedBy.trim();
        targets = List.copyOf(targets == null ? List.of() : targets);
        followUp = List.copyOf(followUp == null ? List.of() : followUp);
        claimChecks = List.copyOf(claimChecks == null ? List.of() : claimChecks);
    }

    /** Back-compat 4-arg constructor (no claimChecks; code/test-reviewer + RC2a). */
    public DeterministicZone(String provenance, String producedBy, List<TargetReview> targets,
                             List<FollowUp> followUp) {
        this(provenance, producedBy, targets, followUp, List.of());
    }
}
