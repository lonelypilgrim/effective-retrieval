package io.effective.retrieval.core.api.model;

import java.util.Objects;

/**
 * Feature 178 — the per-edge-type metadata unit declared by a plugin through the additive
 * {@link PluginDescriptor#edgeTypeDeclarations()} SPI.
 *
 * <p>The edge-type vocabulary in this engine is a set of free-form namespaced strings (the
 * {@link Link#type()} value). This record carries the advisory metadata for one such type so the
 * core {@code EdgeTypeRegistry} can aggregate a queryable, versioned vocabulary.
 *
 * <p>In v1 (Option C, plugin-first) core hardcodes NO framework-specific metadata: every type a
 * plugin declares only via {@code linkTypes()} derives a default {@code {name, "", "varies", 1}}.
 * A plugin MAY populate richer metadata incrementally; if it pins a {@code confidenceClass} it MUST
 * use the type's real extractor {@link Confidence} literal (never a guess).
 *
 * @param name            the {@link Link#type()} string (namespaced/bare lower-case); the
 *                        namespaced-syntax validation happens at registry build time
 *                        ({@code NamespacedName.requireValid}), not here.
 * @param description     short human/agent string; may be empty (advisory v1); non-null.
 * @param confidenceClass one of {@code EXACT|INFERRED|HEURISTIC|MANUAL|varies}; the token-set
 *                        validation happens at registry build time; non-blank.
 * @param version         {@code >= 1}; the v1 freeze is {@code 1}.
 * @param reportWhenDropped Feature 268 (FR-011) — additive opt-in: when {@code true}, a link of this
 *                        type whose source/target is pruned at snapshot construction is structurally
 *                        meaningful and is surfaced by the {@code link.dangling} detector. Defaults to
 *                        {@code false} (default-not-reported) for the legacy 4-arg constructor and for
 *                        any link type that does not opt in. Framework knowledge of WHICH types matter
 *                        stays in the declaring plugin (Principle I).
 * @param negativeClaimPosture Feature 321 (FR-018/FR-019) — additive: whether ABSENCE of a link of this
 *                        type in the graph licenses a negative conclusion about the program.
 *                        {@link NegativeClaimPosture#CLOSED} asserts the producer enumerates this
 *                        relation completely; it is defensible only where the relation is read off a
 *                        declaration in the source being parsed. Defaults to
 *                        {@link NegativeClaimPosture#OPEN} for the legacy constructors and for any
 *                        type that does not declare one — an undeclared type must never be read as
 *                        claiming completeness. Like {@code reportWhenDropped}, the knowledge of WHICH
 *                        types are complete stays in the declaring plugin (Principle I).
 */
public record EdgeTypeDeclaration(
        String name,
        String description,
        String confidenceClass,
        int version,
        boolean reportWhenDropped,
        io.effective.retrieval.core.api.model.claims.NegativeClaimPosture negativeClaimPosture
) {
    public EdgeTypeDeclaration {
        Objects.requireNonNull(name, "name");
        if (name.isBlank()) {
            throw new IllegalArgumentException("edge-type declaration name must not be blank");
        }
        Objects.requireNonNull(description, "description");
        Objects.requireNonNull(confidenceClass, "confidenceClass");
        if (confidenceClass.isBlank()) {
            throw new IllegalArgumentException("edge-type declaration confidenceClass must not be blank");
        }
        if (version < 1) {
            throw new IllegalArgumentException("edge-type declaration version must be >= 1: " + version);
        }
        // Feature 321: a null posture is the SAFE default, never an error — a plugin that says nothing
        // about completeness must not be read as claiming it.
        negativeClaimPosture = negativeClaimPosture == null
                ? io.effective.retrieval.core.api.model.claims.NegativeClaimPosture.defaultPosture()
                : negativeClaimPosture;
    }

    /**
     * Feature 321 — back-compat 5-arg constructor: {@code negativeClaimPosture} defaults to
     * {@link io.effective.retrieval.core.api.model.claims.NegativeClaimPosture#OPEN}. Every pre-321
     * caller keeps compiling and keeps the safe default, so a type that never declared a posture can
     * never accidentally assert closed-world completeness.
     */
    public EdgeTypeDeclaration(String name, String description, String confidenceClass, int version,
                               boolean reportWhenDropped) {
        this(name, description, confidenceClass, version, reportWhenDropped,
                io.effective.retrieval.core.api.model.claims.NegativeClaimPosture.defaultPosture());
    }

    /**
     * Feature 268 — back-compat 4-arg constructor: {@code reportWhenDropped} defaults to {@code false}
     * (default-not-reported). Every pre-268 caller keeps compiling and keeps the opt-out default, so a
     * missing declaration can never accidentally opt a link type into dangling-detection.
     */
    public EdgeTypeDeclaration(String name, String description, String confidenceClass, int version) {
        this(name, description, confidenceClass, version, false);
    }
}
