package io.effective.retrieval.mcp;

import io.effective.retrieval.core.runtime.context.EvidenceRecord;
import io.effective.retrieval.core.runtime.explain.ProofTrace;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.render.ExplainRelatedRenderer;
import io.effective.retrieval.mcp.render.RenderDispatch;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Bound a target explanation by whole paths, including each retained path's original witnesses. */
final class ProofResponseBounder {
    private static final String CODE = "retrieval.response_truncated";
    private final McpResponseSizer sizer;
    private final int limit;

    ProofResponseBounder(McpResponseSizer sizer, int limit) {
        if (limit < 2) throw new IllegalArgumentException("No JSON object fits the response limit");
        this.sizer = sizer;
        this.limit = limit;
    }

    static boolean target(Map<?, ?> page) {
        return page.containsKey("style") && (page.containsKey("paths") || page.containsKey("whyNot"));
    }

    Object bound(Map<?, ?> page) {
        int count = list(page.get("paths")).size();
        boolean summary = "summary".equals(page.get("style"));
        McpResponseSizer.SizeEstimate size = sizer.estimate(page, limit);
        if (size.serializationFallback()) return omission(page, count, "proof_unavailable", summary);
        boolean fitsOriginal = !size.exceededLimit() && size.bytes() <= limit;
        if (count == 0) return fitsOriginal ? page : omission(page, 0, "explanation_too_large", summary);
        List<Map<String, Object>> paths = rows(page, "paths");
        List<Map<String, Object>> packet = rows(page, "evidencePacket");
        List<Set<String>> citations = new ArrayList<>();
        for (Map<String, Object> path : paths) {
            List<Map<String, Object>> hops = rows(path, "hops");
            path.remove("hopsDefaults");
            path.put("hops", hops);
            Set<String> refs = new HashSet<>();
            for (Map<String, Object> hop : hops) {
                for (Object ref : list(hop.get("evidenceRefs"))) {
                    if (!(ref instanceof String id) || id.isBlank()) return omission(page, count, "proof_unavailable", summary);
                    refs.add(id);
                }
            }
            citations.add(refs);
        }
        if (!valid(citations, packet.stream().map(row -> row.get("id")).toList(), summary)) {
            return omission(page, count, "proof_unavailable", summary);
        }

        if (fitsOriginal) return page;

        // Compaction can hoist a common field at a threshold. Byte sizes need not be monotone.
        for (int keep = count - 1; keep > 0; keep--) {
            var candidate = copy(page);
            candidate.remove("pathsDefaults");
            candidate.remove("evidencePacketDefaults");
            candidate.put("paths", List.copyOf(paths.subList(0, keep)));
            if (!summary) {
                Set<String> refs = union(citations, keep);
                candidate.put("evidencePacket", packet.stream().filter(row -> refs.contains(row.get("id"))).toList());
            }
            describeCut(candidate, keep, count, summary);
            if (fits(candidate)) return candidate;
        }
        return omission(page, count, "first_path_too_large", summary);
    }

    Object rendered(RenderedProof original) {
        ProofTrace trace = original.trace;
        boolean summary = "summary".equals(trace.style());
        int count = trace.paths().size();
        var size = sizer.estimate(original, limit);
        List<Set<String>> citations = new ArrayList<>();
        for (var path : trace.paths()) {
            Set<String> refs = new HashSet<>();
            for (var hop : path.hops()) refs.addAll(hop.evidenceRefs());
            citations.add(refs);
        }
        boolean valid = !size.serializationFallback() && (summary
                || valid(citations, trace.evidencePacket().stream().map(EvidenceRecord::id).toList(), false));
        if (valid && !size.exceededLimit() && size.bytes() <= limit) return new LinkedHashMap<>(original);
        String hint = hint(summary);
        var renderer = new ExplainRelatedRenderer(original.format);
        for (int keep = valid ? count - 1 : 0; keep > 0; keep--) {
            Set<String> ids = union(citations, keep);
            var packet = trace.evidencePacket().stream().filter(ev -> ids.contains(ev.id())).toList();
            var prefix = new ProofTrace(trace.from(), trace.to(), trace.generationId(), trace.freshness(),
                    trace.style(), trace.paths().subList(0, keep), null, packet, true, trace.diagnostics(),
                    trace.allowedLinkTypes());
            String text = renderer.render(prefix) + notice(keep, count, "response_too_large", hint);
            var candidate = RenderDispatch.envelope(text, original.format);
            if (fits(candidate)) return candidate;
        }
        String reason = !valid ? "proof_unavailable" : count == 0 ? "explanation_too_large" : "first_path_too_large";
        String message = notice(0, count, reason, hint) + String.join("\n", trace.diagnostics());
        return fallback(RenderDispatch.envelope(message, original.format));
    }

    private static String notice(int keep, int count, String reason, String hint) {
        return CODE + " " + reason + " returnedPaths=" + keep + " omittedPaths=" + (count - keep)
                + ". " + hint + "\n";
    }

    private static Set<String> union(List<Set<String>> citations, int count) {
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < count; i++) ids.addAll(citations.get(i));
        return ids;
    }

    private static boolean valid(List<Set<String>> citations, List<?> packet, boolean summary) {
        Set<?> ids = new HashSet<>(packet);
        return (!summary || ids.isEmpty()) && ids.size() == packet.size()
                && ids.stream().allMatch(key -> key instanceof String id && !id.isBlank())
                && ids.containsAll(union(citations, citations.size()));
    }

    private boolean fits(Object candidate) {
        var size = sizer.estimate(candidate, limit);
        return !size.serializationFallback() && !size.exceededLimit() && size.bytes() <= limit;
    }

    private static String hint(boolean summary) {
        return summary ? "Narrow allowedLinkTypes or lower maxDepth."
                : "Try style=summary or narrow allowedLinkTypes or maxDepth.";
    }

    private void describeCut(Map<String, Object> page, int keep, int count, boolean summary) {
        page.put("truncated", true);
        page.put("returnedPaths", keep);
        page.put("omittedPaths", count - keep);
        page.put("narrowingHint", hint(summary));
        var diagnostics = new ArrayList<Object>(list(page.get("diagnostics")));
        if (!diagnostics.contains(CODE)) diagnostics.add(CODE);
        page.put("diagnostics", diagnostics);
        var completeness = copy(page.get("completeness"));
        var bounds = new ArrayList<Object>(list(completeness.get("bounds")));
        bounds.add(Map.of("name", "maxResponseSize", "limit", limit, "relaxable", false));
        completeness.put("state", keep > 0 ? "truncated" : "budget-partial");
        completeness.put("bounds", bounds);
        page.put("completeness", completeness);
    }

    private Object omission(Map<?, ?> original, int count, String reason, boolean summary) {
        Map<String, Object> page = new LinkedHashMap<>();
        page.put("reason", reason);
        page.put("diagnostics", original.get("diagnostics"));
        page.put("completeness", original.get("completeness"));
        describeCut(page, 0, count, summary);
        return fallback(page);
    }

    /** Size the final diagnostic envelope, including any original traversal limits. */
    private Object fallback(Map<String, Object> page) {
        if (ResponseJson.toJson(page).getBytes(StandardCharsets.UTF_8).length <= limit) return page;
        Map<String, String> code = Map.of("code", CODE);
        return ResponseJson.toJson(code).getBytes(StandardCharsets.UTF_8).length <= limit ? code : Map.of();
    }

    private static List<?> list(Object value) {
        return value instanceof List<?> items ? items : List.of();
    }

    private static Map<String, Object> copy(Object value) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (value instanceof Map<?, ?> map) map.forEach((key, item) -> result.put((String) key, item));
        return result;
    }

    /** Both raw and already compacted proof rows can reach this seam. Explicit row fields win. */
    private static List<Map<String, Object>> rows(Map<?, ?> page, String key) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Object item : list(page.get(key))) {
            Map<String, Object> row = copy(page.get(key + "Defaults"));
            row.putAll(copy(item));
            result.add(row);
        }
        return result;
    }
}
