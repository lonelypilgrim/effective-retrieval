package io.effective.retrieval.core.runtime.review;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.review.ArchitectureSection.HubFact;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 225 (first increment): a deterministic, pure-given-its-inputs detector that turns the already-built
 * {@link ArchitectureFactsIndex} graph facts into review {@code smells} findings for a single target class.
 *
 * <p>Two threshold-free kinds (D1), both reusing an existing determination so there is no arbitrary numeric
 * threshold:
 * <ul>
 *   <li>{@code dependency.cycle} — emitted FIRST (D5 order) when the target's MODULE is cyclic
 *       ({@code facts.cycle(module).cyclic()}). Module-scoped, attributed to the class subject (D7); evidence is
 *       the bounded module cycle path; {@code metrics.cycleLength} is {@code path.size()} verbatim (D8 — the
 *       {@code start→…→start} path counts the closing repeat). Severity {@code warning} (D6, a structural
 *       defect).</li>
 *   <li>{@code dependency.hub} — emitted SECOND when {@code facts.hub(snapshot, targetId).isHub()} (top-N by
 *       total degree). Severity {@code info} (D6, an attention hint, not a defect).</li>
 * </ul>
 *
 * <p>Findings keep the {@code Map<String, Object>} contract (D2); each carries a non-blank {@code String}
 * {@code artifactId} (the Feature-218 anchor consumer contract). Each map uses a {@link LinkedHashMap} for a
 * stable key order, and the list order is fixed (cycle then hub), so the same snapshot + target yields
 * byte-identical findings (D5). When the target exhibits neither kind the list is empty (the caller still marks
 * {@code detectorAvailable=true} — "ran, found nothing" ≠ "no detector", D3).
 */
final class ReviewSmellDetector {

    static final String KIND_CYCLE = "dependency.cycle";
    static final String KIND_HUB = "dependency.hub";

    /**
     * Detect the smell findings for {@code targetArtifactId} (a class subject) in {@code module} (its
     * {@code Artifact.module()} — never blank; the caller normalizes via {@code module()} exactly as the
     * architecture section does). Pure: depends only on {@code snapshot}, the prebuilt {@code facts} index, the
     * target id, and the module.
     */
    List<Map<String, Object>> detect(GraphSnapshot snapshot, ArchitectureFactsIndex facts,
                                     String targetArtifactId, String module) {
        List<Map<String, Object>> findings = new ArrayList<>();

        // 1) dependency.cycle (first, D5) — MODULE-scoped, attributed to the class subject (D7).
        ArchitectureFactsIndex.CycleResult cycle = facts.cycle(module);
        if (cycle.cyclic()) {
            Map<String, Object> metrics = new LinkedHashMap<>();
            metrics.put("cycleLength", cycle.path().size()); // D8: path is start→…→start.
            Map<String, Object> finding = new LinkedHashMap<>();
            finding.put("smellId", KIND_CYCLE + ":" + targetArtifactId);
            finding.put("smellKind", KIND_CYCLE);
            finding.put("artifactId", targetArtifactId);
            finding.put("severity", "warning");
            finding.put("metrics", metrics);
            finding.put("evidence", cycle.path());
            finding.put("explanation", "Module '" + module + "' participates in a dependency cycle ("
                    + String.join(" -> ", cycle.path()) + "). This is a module-scoped architecture smell: the "
                    + "class is attributed because it lives in this module, not because the class itself is in "
                    + "the cycle.");
            findings.add(finding);
        }

        // 2) dependency.hub (second, D5) — top-N-by-degree coupling hint.
        HubFact hub = facts.hub(snapshot, targetArtifactId);
        if (hub.isHub()) {
            Map<String, Object> metrics = new LinkedHashMap<>();
            metrics.put("afferent", hub.afferent());
            metrics.put("efferent", hub.efferent());
            Map<String, Object> finding = new LinkedHashMap<>();
            finding.put("smellId", KIND_HUB + ":" + targetArtifactId);
            finding.put("smellKind", KIND_HUB);
            finding.put("artifactId", targetArtifactId);
            finding.put("severity", "info");
            finding.put("metrics", metrics);
            finding.put("explanation", "Artifact is a dependency hub (top-by-degree): " + hub.afferent()
                    + " incoming and " + hub.efferent() + " outgoing edges. High coupling is a maintainability "
                    + "attention hint, not a defect.");
            findings.add(finding);
        }

        return List.copyOf(findings);
    }
}
