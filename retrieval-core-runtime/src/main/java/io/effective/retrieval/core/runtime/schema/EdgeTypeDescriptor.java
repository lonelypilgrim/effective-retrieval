package io.effective.retrieval.core.runtime.schema;

import java.util.List;
import java.util.Objects;

/**
 * Feature 178 — one entry in the {@link EdgeTypeRegistry}: the aggregated, queryable record for a
 * single edge (link) type, built from the plugins' {@code edgeTypeDeclarations()} SPI.
 *
 * @param name            the edge-type string (the registry key; the {@code Link.type()} value).
 * @param owningPlugins   SORTED, de-duplicated list of declaring plugin ids; usually one
 *                        ({@code has_risk} has four; the {@code manual.*} reserved prefix = {@code [core]}).
 * @param description     advisory metadata from the declaring plugin's declaration (v1 default {@code ""};
 *                        NO central core seed).
 * @param confidenceClass advisory metadata from the declaring plugin's declaration (v1 default
 *                        {@code "varies"}; {@code manual.*} = {@code MANUAL}; NO central core seed).
 * @param version         the freeze version (v1 = 1).
 * @param reportWhenDropped Feature 268 (FR-011) — the additive dangling-detection opt-in surfaced from the
 *                        declaring plugin's {@link io.effective.retrieval.core.api.model.EdgeTypeDeclaration};
 *                        {@code true} iff a drop of this link type is structurally meaningful. Default
 *                        {@code false} (default-not-reported).
 * @param negativeClaimPosture Feature 321 (FR-018/FR-019) — whether ABSENCE of a link of this type
 *                        licenses a negative conclusion about the program, surfaced from the declaring
 *                        plugin's {@link io.effective.retrieval.core.api.model.EdgeTypeDeclaration}.
 *                        Default {@code OPEN}. Merged across co-declarers with OPEN-WINS — the inverse
 *                        of {@code reportWhenDropped}'s OR — because {@code CLOSED} is the stronger
 *                        claim and one owner declining to assert completeness must win.
 */
public record EdgeTypeDescriptor(
        String name,
        List<String> owningPlugins,
        String description,
        String confidenceClass,
        int version,
        boolean reportWhenDropped,
        io.effective.retrieval.core.api.model.claims.NegativeClaimPosture negativeClaimPosture
) {
    public EdgeTypeDescriptor {
        Objects.requireNonNull(name, "name");
        owningPlugins = List.copyOf(owningPlugins == null ? List.of() : owningPlugins);
        Objects.requireNonNull(description, "description");
        Objects.requireNonNull(confidenceClass, "confidenceClass");
        negativeClaimPosture = negativeClaimPosture == null
                ? io.effective.retrieval.core.api.model.claims.NegativeClaimPosture.defaultPosture()
                : negativeClaimPosture;
    }

    /**
     * Feature 321 — back-compat 6-arg constructor: {@code negativeClaimPosture} defaults to
     * {@code OPEN}, so every pre-321 construction site keeps compiling with the safe default.
     */
    public EdgeTypeDescriptor(String name, List<String> owningPlugins, String description,
                              String confidenceClass, int version, boolean reportWhenDropped) {
        this(name, owningPlugins, description, confidenceClass, version, reportWhenDropped,
                io.effective.retrieval.core.api.model.claims.NegativeClaimPosture.defaultPosture());
    }

    /**
     * Feature 268 — back-compat 5-arg constructor: {@code reportWhenDropped} defaults to {@code false}.
     * Keeps every pre-268 descriptor construction site compiling with the opt-out default.
     */
    public EdgeTypeDescriptor(String name, List<String> owningPlugins, String description,
                              String confidenceClass, int version) {
        this(name, owningPlugins, description, confidenceClass, version, false);
    }
}
