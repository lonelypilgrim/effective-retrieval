package io.effective.retrieval.core.api.model.review;

import java.util.List;

/**
 * Feature 214 (RC2a): the per-target architecture facts for the {@code architecture-reviewer} role.
 * Flag-and-explain only — these are deterministic signals, never prescriptive refactor advice (the
 * highest false-positive review tier).
 *
 * @param module             the target's Maven module label ({@code Artifact.module()}; {@code "root"} or
 *                           blank when unknown)
 * @param instability        MODULE-level Martin instability {@code I=Ce/(Ca+Ce)} with its inputs, or
 *                           {@code null} when not derivable (module unknown or {@code Ce+Ca==0}). Class-level
 *                           instability is NOT available in the graph.
 * @param cyclic             whether the target's module participates in a {@code declares_dependency} cycle
 * @param cyclePath          the bounded module-path cycle evidence (empty when not cyclic)
 * @param cyclePathTruncated whether {@code cyclePath} was bounded (build-time cap) — honest truncation
 * @param hub                the target's structural hub signal (afferent/efferent degree + top-N membership)
 * @param role               the target's {@code ArchitecturalRole} token, or {@code ""} when unclassified
 */
public record ArchitectureSection(
        String module,
        InstabilityFact instability,
        boolean cyclic,
        List<String> cyclePath,
        boolean cyclePathTruncated,
        HubFact hub,
        String role) {

    public ArchitectureSection {
        module = module == null ? "" : module;
        cyclePath = cyclePath == null ? List.of() : List.copyOf(cyclePath);
        role = role == null ? "" : role;
    }

    /** Module-level Martin instability {@code I=Ce/(Ca+Ce)} with its raw inputs exposed for inspection. */
    public record InstabilityFact(double value, int ce, int ca) {
    }

    /** Structural hub signal: afferent (incoming) + efferent (outgoing) link degree + top-N membership. */
    public record HubFact(int afferent, int efferent, boolean isHub) {
    }
}
