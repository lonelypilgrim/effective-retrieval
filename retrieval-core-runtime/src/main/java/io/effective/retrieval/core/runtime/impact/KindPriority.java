package io.effective.retrieval.core.runtime.impact;

import java.util.Set;

/**
 * Feature 229 — the pure, total, deterministic kind-priority tier classifier used as the SECONDARY
 * key of the impact ranking comparator (after hopDistance, before artifactId).
 *
 * <p>Tiers (lower sorts first within a hop ring):
 * <ul>
 *   <li><b>0 — code/structural</b>: the eleven {@code java.*} declaration kinds emitted by the
 *       java-source plugin ({@link #CODE_KINDS}). Verified against {@code JavaSourceRetrievalPlugin}.
 *       Note this is an EXPLICIT set, NOT a {@code java.} prefix — {@code javadoc.*} / {@code migration.risk}
 *       are not tier 0.</li>
 *   <li><b>2 — known non-code</b>: any kind not tier-0 that IS present in the runtime-injected
 *       {@code declaredArtifactKinds} vocabulary (Feature 204) — e.g. {@code config.property},
 *       {@code db.table}, {@code spring.bean}, {@code liquibase.changeset}, {@code migration.risk}.</li>
 *   <li><b>1 — unknown/unmapped</b>: any kind not tier-0 and not in the declared vocabulary
 *       (including a null/empty vocabulary, and the {@code unknown} sentinel for unresolved hops).
 *       A deterministic MIDDLE tier so a new code-like plugin kind is not buried below config noise
 *       yet does not outrank verified Java code.</li>
 * </ul>
 *
 * <p>Pure: no I/O, no graph access; deterministic from inputs alone. Null-safe and total.
 */
public final class KindPriority {

    /** The eleven {@code java.*} declaration kinds (tier 0). Immutable. */
    public static final Set<String> CODE_KINDS = Set.of(
            "java.class",
            "java.interface",
            "java.enum",
            "java.record",
            "java.annotation",
            "java.method",
            "java.constructor",
            "java.field",
            "java.enum_constant",
            "java.record_component",
            "java.annotation_member");

    private KindPriority() {
    }

    /**
     * Classify an artifact kind into tier 0 (code) / 2 (known non-code) / 1 (unknown/unmapped).
     *
     * @param artifactKind the artifact kind string (may be null)
     * @param declaredKinds the runtime-injected declared-kind vocabulary (may be null/empty)
     * @return 0, 1, or 2 (lower sorts first)
     */
    public static int tier(String artifactKind, Set<String> declaredKinds) {
        if (artifactKind != null && CODE_KINDS.contains(artifactKind)) {
            return 0;
        }
        if (artifactKind != null && declaredKinds != null && declaredKinds.contains(artifactKind)) {
            return 2;
        }
        return 1;
    }
}
