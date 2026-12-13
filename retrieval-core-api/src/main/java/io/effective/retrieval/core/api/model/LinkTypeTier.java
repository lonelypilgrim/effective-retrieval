package io.effective.retrieval.core.api.model;

/**
 * Feature 371 — the core-owned, framework-agnostic semantic vocabulary over link types.
 *
 * <p>Promoted verbatim from {@code retrieval-cluster-api}'s {@code WeightTier}, which had been this
 * vocabulary all along while being reachable only from clustering. The numeric weights are
 * <b>copied exactly</b>: SC-013 pins the clustering projection byte-identical across the promotion,
 * so a changed weight here is a silent behavioural change to clustering, not a refactor.
 *
 * <p><b>Why a closed enum in core is legal here.</b> Constitution Principle II forbids
 * "closed enums for plugin-defined artifact kinds or link types". These are neither: they are
 * generic relationship strengths that name no framework, and the <i>membership</i> — which link type
 * sits in which tier — stays entirely with the declaring plugin via
 * {@link io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution}. Core owns the
 * vocabulary; plugins own the meaning.
 *
 * <p>The tier answers "how strongly does this edge relate two artifacts". It does <b>not</b> answer
 * what the edge <i>means</i> — {@code table.read_by} implying a READ access mode is semantic-operation
 * knowledge that a tier cannot carry, and the consumers holding that knowledge are deliberately left
 * alone (feature 371 FR-009).
 */
public enum LinkTypeTier {
    STRUCTURAL_STRONG(1.00),
    CROSS_STACK(0.80),
    DATA_ACCESS(0.70),
    STRUCTURAL_MEDIUM(0.65),
    TEST(0.55),
    CONFIG(0.40),
    WEAK(0.15);

    private final double weight;

    LinkTypeTier(double weight) {
        this.weight = weight;
    }

    /** The relationship strength in {@code [0.15, 1.00]}. */
    public double weight() {
        return weight;
    }

    /**
     * The weight expressed in basis points, the scale {@code RelatedExpansionPolicy} already uses.
     *
     * <p>Used only where a link type has <b>no</b> explicit weight in the frozen packet table: an
     * explicit entry always wins (FR-007), so {@code calls} keeps its {@code 9000} even though
     * java-source declares it {@link #STRUCTURAL_MEDIUM} (6500). That divergence is real and expected;
     * it is why explicit-wins is a requirement rather than a preference.
     */
    public int weightBp() {
        return (int) Math.round(weight * 10_000);
    }
}
