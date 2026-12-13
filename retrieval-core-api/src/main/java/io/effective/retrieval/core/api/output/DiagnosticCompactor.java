package io.effective.retrieval.core.api.output;

import io.effective.retrieval.core.api.model.Diagnostic;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 130 (T010 / review-I1) — converts the {@link Diagnostic} <em>record</em> to a compact
 * {@link LinkedHashMap} so the shared serializer's Rule 1 (null/empty omission) can walk it. Record
 * fields are NOT visited by {@code stripEmpties} (it descends only Map/List trees), so a raw embedded
 * {@code Diagnostic} leaks its own null/empty fields ({@code affectedArtifactIds:[]},
 * {@code recommendedAction:null}, {@code details:{}}, …). Mapping it closes that leak.
 *
 * <p>Field treatment:
 * <ul>
 *   <li>{@code code}/{@code severity}/{@code message}/{@code producer}/{@code generationId}/
 *       {@code recommendedAction} — copied verbatim (Rule 1 drops them if null/blank).</li>
 *   <li>{@code sourceLocation} — copied verbatim. This is a DIAGNOSTIC location string, a distinct,
 *       allowed field (NOT the artifact-ref {@code sourceLocation} that Rule 2 drops); the contract
 *       harness must not false-positive on it.</li>
 *   <li>{@code affectedArtifactIds}/{@code details} — copied (Rule 1 drops when empty).</li>
 *   <li>{@code evidence} — projected to the compact {@link EvidenceSummary} (FR-012) instead of the
 *       verbose full array.</li>
 * </ul>
 */
public final class DiagnosticCompactor {

    private DiagnosticCompactor() {
    }

    /** Compact a list of diagnostics to a list of maps, or {@code null} when the input is null/empty. */
    public static List<Map<String, Object>> compact(List<Diagnostic> diagnostics) {
        if (diagnostics == null || diagnostics.isEmpty()) {
            return null;
        }
        List<Map<String, Object>> out = new ArrayList<>(diagnostics.size());
        for (Diagnostic d : diagnostics) {
            out.add(toMap(d));
        }
        return out;
    }

    /** Compact a single diagnostic to a map (null/empty sub-fields are left for Rule 1 to drop). */
    public static Map<String, Object> toMap(Diagnostic d) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", d.code());
        if (d.severity() != null) {
            m.put("severity", d.severity().name());
        }
        m.put("message", d.message());
        m.put("affectedArtifactIds", d.affectedArtifactIds());
        m.put("sourceLocation", d.sourceLocation());
        Map<String, Object> evidence = EvidenceSummary.of(d.evidence());
        if (evidence != null) {
            m.put("evidence", evidence);
        }
        m.put("recommendedAction", d.recommendedAction());
        m.put("generationId", d.generationId());
        m.put("producer", d.producer());
        m.put("details", d.details());
        return m;
    }
}
