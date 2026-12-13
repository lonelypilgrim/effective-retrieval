package io.effective.retrieval.core.api.output;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 130 (T007/T010) — the compact projection of an artifact's evidence list. Replaces the
 * verbose full {@link Evidence} array embedded in composite-tool payloads (flow steps, structure
 * relationships, get_artifact) with a bounded {@code {count, bestConfidence, primary}} summary, so
 * the wire stays small while the most actionable evidence (the highest-confidence locator) is kept.
 *
 * <p>Full evidence remains available via {@code projection=full}, {@code get_artifact}, and
 * {@code describe_artifact_structure} (FR-012). The summary is a lossless-for-navigation projection:
 * {@code count} preserves how much evidence exists; {@code primary} preserves the single best locator.
 *
 * <p>Rendered as a {@link LinkedHashMap} (the pipeline currency — {@code core-api} carries no JSON
 * dependency) via {@link #toMap()}; the shared serializer's Rule 1 then drops any null sub-field of
 * {@code primary} (e.g. a missing {@code startLine}).
 */
public final class EvidenceSummary {

    private EvidenceSummary() {
    }

    /**
     * Build the compact {@code {count, bestConfidence, primary{path,startLine,endLine,reason}}} map
     * from an evidence list, or {@code null} when the list is null/empty (so the serializer omits the
     * whole {@code evidence} key — no empty-summary placeholder).
     *
     * <p>{@code primary} is the highest-confidence evidence (ties broken by list order — the producer's
     * declared precedence). {@code bestConfidence} is that evidence's confidence name.
     */
    public static Map<String, Object> of(List<Evidence> evidence) {
        if (evidence == null || evidence.isEmpty()) {
            return null;
        }
        Evidence primary = evidence.get(0);
        for (Evidence e : evidence) {
            if (e.confidence() != null && primary.confidence() != null
                    && e.confidence().weight() > primary.confidence().weight()) {
                primary = e;
            }
        }
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("count", evidence.size());
        if (primary.confidence() != null) {
            summary.put("bestConfidence", primary.confidence().name());
        }
        summary.put("primary", primaryMap(primary));
        return summary;
    }

    private static Map<String, Object> primaryMap(Evidence e) {
        Map<String, Object> p = new LinkedHashMap<>();
        if (e.sourcePath() != null) {
            p.put("path", e.sourcePath());
        }
        if (e.lineStart() != null) {
            p.put("startLine", e.lineStart());
        }
        if (e.lineEnd() != null) {
            p.put("endLine", e.lineEnd());
        }
        if (e.reason() != null && !e.reason().isBlank()) {
            p.put("reason", e.reason());
        }
        // Feature 338 (FR-009): emit the producer's locality claim, or say nothing at all. An absent
        // key is not a claim; a null-valued key or a defaulted member would be.
        if (e.precision() != null) {
            p.put("precision", e.precision().name());
        }
        return p;
    }

    /**
     * The FULL evidence list mapped to null-stripped Maps — used by the detail surfaces that keep
     * full evidence (FR-012: {@code get_artifact}, {@code describe_artifact_structure} with full
     * projection). Converting each {@link Evidence} record to a Map lets the serializer's Rule 1 drop
     * its null sub-fields ({@code snippet}, absent line numbers) without losing any present field.
     * Returns {@code null} for a null/empty list (so the {@code evidence} key is omitted entirely).
     */
    public static List<Map<String, Object>> fullList(List<Evidence> evidence) {
        if (evidence == null || evidence.isEmpty()) {
            return null;
        }
        List<Map<String, Object>> out = new ArrayList<>(evidence.size());
        for (Evidence e : evidence) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("producer", e.producer());
            if (e.sourcePath() != null) {
                m.put("sourcePath", e.sourcePath());
            }
            if (e.lineStart() != null) {
                m.put("lineStart", e.lineStart());
            }
            if (e.lineEnd() != null) {
                m.put("lineEnd", e.lineEnd());
            }
            if (e.snippet() != null && !e.snippet().isBlank()) {
                m.put("snippet", e.snippet());
            }
            m.put("reason", e.reason());
            if (e.confidence() != null) {
                m.put("confidence", e.confidence().name());
            }
            // Feature 338 (FR-009): locality of the span, orthogonal to the certainty above. An
            // EXACT-confidence fact whose location is FILE_LEVEL is coherent and common.
            if (e.precision() != null) {
                m.put("precision", e.precision().name());
            }
            out.add(m);
        }
        return out;
    }

    /** The highest-confidence {@link Confidence} across the list, or {@code null} when empty. */
    public static Confidence bestConfidence(List<Evidence> evidence) {
        if (evidence == null || evidence.isEmpty()) {
            return null;
        }
        Confidence best = null;
        for (Evidence e : evidence) {
            if (e.confidence() == null) {
                continue;
            }
            if (best == null || e.confidence().weight() > best.weight()) {
                best = e.confidence();
            }
        }
        return best;
    }
}
