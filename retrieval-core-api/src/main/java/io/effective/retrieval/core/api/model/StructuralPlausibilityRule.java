package io.effective.retrieval.core.api.model;

/**
 * Feature 337 (FR-001/FR-001a) — a plugin's declaration that one of its artifact kinds implies one of
 * its link types, used to detect a structurally impoverished generation.
 *
 * <p>The rule reads: <em>if this generation holds at least {@code minKindCount} artifacts of
 * {@code kind}, then {@code requiredLinkType} must have a non-zero count; otherwise the generation is
 * implausible.</em> The Java source plugin declares {@code ("java.method", 1000, "calls")} — thousands
 * of methods with zero call edges is the {@code alfresco-community-repo} wipe shape (119,176 links,
 * 0 {@code calls}) that features 332 and 333 closed the mechanisms for without adding a detector.
 *
 * <p><strong>Why this is a declaration and not a core constant.</strong> Principle I forbids core
 * knowing that {@code calls} belongs to {@code java.method}; that pairing is the Java plugin's own
 * knowledge, and hardcoding it in core-runtime would be framework semantics in core even though no
 * plugin package is imported. This mirrors feature 249's {@link EntrypointKindDeclaration}, which
 * removed exactly this coupling for entrypoint kinds. Core evaluates the triple without knowing what
 * either string means, and holds no built-in rule to fall back on.
 *
 * <p><strong>A firing rule is a heuristic, never a proof.</strong> A generation that fires no rule has
 * <em>no recorded gap</em> — it is not thereby complete. Rendering a clean verdict as completeness is a
 * defect (FR-001).
 *
 * @param kind a namespaced artifact kind owned by the declaring plugin, e.g. {@code java.method}
 * @param minKindCount the count at or above which the implication is asserted; must be {@code > 0}
 * @param requiredLinkType a namespaced link type owned by the declaring plugin, e.g. {@code calls}
 */
public record StructuralPlausibilityRule(String kind, int minKindCount, String requiredLinkType) {

    public StructuralPlausibilityRule {
        kind = NamespacedName.requireValid(kind, "kind");
        requiredLinkType = NamespacedName.requireValid(requiredLinkType, "requiredLinkType");
        // Rejected rather than normalized: a threshold of 0 (or below) is satisfied by EVERY generation
        // including an empty one, so such a rule would report every project implausible the moment its
        // link type happened to be absent. Silently clamping to 1 would hide the authoring mistake.
        if (minKindCount <= 0) {
            throw new IllegalArgumentException(
                    "minKindCount must be > 0 (kind " + kind + ", got " + minKindCount + ")");
        }
    }
}
