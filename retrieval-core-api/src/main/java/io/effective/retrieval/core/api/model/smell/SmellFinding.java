package io.effective.retrieval.core.api.model.smell;

import io.effective.retrieval.core.api.model.Confidence;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 236 (FR-001): the typed, public structural-smell finding contract — replacing the untyped
 * {@code List<Map<String,Object>>} the 225 review packet emits (the 225 path is left intact per FR-008
 * Option B; this is an INDEPENDENT typed surface for the {@code detect_smells} tool / {@code smells} CLI).
 *
 * <p>Determinism: {@code smellId} is {@code smellKind + ":" + sorted(subjects) joined by ":"} (two distinct
 * cycles through the same module are disambiguated by their full sorted subject set); {@code subjects} are
 * stored SORTED ascending; {@code metrics} is insertion-ordered ({@link LinkedHashMap}). {@code evidence} is
 * typed precisely (cycle/unstable → structural; hub → source-if-available else structural).
 *
 * @param smellId      stable deterministic id = kind + ":" + sorted subjects joined by ":"
 * @param smellKind    namespaced kind: {@code dependency.cycle} / {@code dependency.hub} / {@code dependency.unstable}
 * @param subjects     stable artifact/module ids, sorted ascending
 * @param evidence     typed evidence entries (source or structural)
 * @param metrics      insertion-ordered metrics (cycleSize / fanIn / fanOut / instability + transparency fields)
 * @param confidence   worst-of the underlying links' confidence
 * @param severityBand deterministic, rule-weighted band ("warning" | "info"); orders attention, NOT a verdict
 * @param explanation  deterministic templated string (NOT LLM)
 * @param followUp     follow-up handles (e.g. {@code impact@artifactId=X})
 */
public record SmellFinding(
        String smellId,
        String smellKind,
        List<String> subjects,
        List<SmellEvidence> evidence,
        Map<String, Object> metrics,
        Confidence confidence,
        String severityBand,
        String explanation,
        List<String> followUp
) {
    public SmellFinding {
        subjects = List.copyOf(subjects == null ? List.of() : subjects);
        evidence = List.copyOf(evidence == null ? List.of() : evidence);
        // metrics: preserve insertion order (NO Map.copyOf — per-JVM iteration order would break byte stability).
        metrics = metrics == null ? Map.of() : new LinkedHashMap<>(metrics);
        followUp = List.copyOf(followUp == null ? List.of() : followUp);
    }

    /**
     * Build a finding, sorting {@code subjects} ascending and deriving the deterministic {@code smellId}
     * (kind + ":" + sorted subjects joined by ":"). The single construction entry point used by callers.
     */
    public static SmellFinding of(String smellKind, List<String> subjects, List<SmellEvidence> evidence,
                                  Map<String, Object> metrics, Confidence confidence, String severityBand,
                                  String explanation, List<String> followUp) {
        if (smellKind == null || smellKind.isBlank()) {
            throw new IllegalArgumentException("smellKind is required");
        }
        if (subjects == null || subjects.isEmpty()) {
            throw new IllegalArgumentException("at least one subject is required");
        }
        List<String> sorted = new ArrayList<>(subjects);
        sorted.sort(java.util.Comparator.naturalOrder());
        String smellId = smellKind + ":" + String.join(":", sorted);
        return new SmellFinding(smellId, smellKind, sorted, evidence, metrics, confidence, severityBand,
                explanation, followUp);
    }

    /** The deterministic severityBand DESC weight (warning ranks above info; an unknown band ranks lowest). */
    public static int severityWeight(String severityBand) {
        if ("warning".equals(severityBand)) {
            return 2;
        }
        if ("info".equals(severityBand)) {
            return 1;
        }
        return 0;
    }
}
