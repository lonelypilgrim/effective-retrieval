package io.effective.retrieval.mcp.render;

import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.api.output.ArtifactRefFactory;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 053 D7: renders {@link RetrievalService.TracePathResult} to
 * markdown or plain text. The trace_path result is a list of artifact-id
 * chains plus a flat list of hops with link metadata; we project the
 * primary path into a hop-by-hop chain and surface remaining paths as
 * additional sections. The JSON projection is produced by
 * {@link #toPayload(RetrievalService.TracePathResult, RetrievalStatus)}.
 */
public final class TracePathRenderer {

    private final ResponseFormat format;

    public TracePathRenderer(ResponseFormat format) {
        this.format = format == null ? ResponseFormat.MARKDOWN : format;
    }

    /**
     * Feature 130 (T035/T036): the single compact JSON payload for {@code trace_path}, shared by the
     * MCP tool and the CLI {@code trace} command (FR-016 parity). The bare-id {@code paths} stay as
     * id-sequences, but each {@code hop} is now the uniform compact {@link ArtifactRefFactory}
     * reference (built from its flat {@code sourceLocation} string) plus {@code linkType}/{@code
     * linkReason} — so trace hops carry no {@code artifactId}/{@code sourceLocation} STRING (Rule 2)
     * and the constant per-hop fields hoist into {@code hopsDefaults}. Rule 1 then drops every empty
     * array (no path ⇒ no {@code hops}/{@code diagnostics}).
     */
    public static Map<String, Object> toPayload(RetrievalService.TracePathResult trace, RetrievalStatus status) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("generationId", generationId(trace, status));
        List<Map<String, Object>> hops = compactHops(trace);
        payload.put("data", List.of(mapOf(
                "freshness", trace.freshness(),
                "paths", trace.paths(),
                "hops", hops)));
        payload.put("summary", summary(trace));
        payload.put("followupHandles", List.of());
        payload.put("truncated", false);
        payload.put("diagnostics", trace.diagnostics());
        payload.put("freshness", trace.freshness());
        payload.put("paths", trace.paths());
        payload.put("hops", hops);
        payload.put("responseSizeBytes", selfMeasuredSize(payload));
        return payload;
    }

    /** Each TraceHop → the uniform compact ArtifactRef (no artifactId/sourceLocation string) + link fields. */
    private static List<Map<String, Object>> compactHops(RetrievalService.TracePathResult trace) {
        List<Map<String, Object>> hops = new ArrayList<>();
        for (RetrievalService.TraceHop hop : trace.hops()) {
            Map<String, Object> ref = ArtifactRefFactory.compactRefFromSourceLocation(
                    hop.artifactId(), null, null, null, hop.sourceLocation(), null);
            if (hop.linkType() != null && !hop.linkType().isBlank()) {
                ref.put("linkType", hop.linkType());
            }
            if (hop.linkReason() != null && !hop.linkReason().isBlank()) {
                ref.put("linkReason", hop.linkReason());
            }
            hops.add(ref);
        }
        return hops;
    }

    private static String generationId(RetrievalService.TracePathResult trace, RetrievalStatus status) {
        if (status != null && status.graphGenerationId() != null && !status.graphGenerationId().isBlank()) {
            return status.graphGenerationId();
        }
        if (status != null && status.artifactGenerationId() != null && !status.artifactGenerationId().isBlank()) {
            return status.artifactGenerationId();
        }
        return "trace_path:" + trace.freshness();
    }

    private static String summary(RetrievalService.TracePathResult trace) {
        int pathCount = trace.paths().size();
        int hopCount = trace.hops().size();
        if (!trace.diagnostics().isEmpty() && pathCount == 0) {
            return "No trace path found; " + trace.diagnostics().size() + " diagnostic(s) emitted.";
        }
        return pathCount + " trace path(s), " + hopCount + " hop(s)";
    }

    private static Map<String, Object> mapOf(String k1, Object v1, String k2, Object v2, String k3, Object v3) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put(k1, v1);
        m.put(k2, v2);
        m.put(k3, v3);
        return m;
    }

    private static int selfMeasuredSize(Map<String, Object> payload) {
        int previous = -1;
        int current = ResponseJson.toJson(payload).getBytes(StandardCharsets.UTF_8).length;
        while (current != previous) {
            previous = current;
            payload.put("responseSizeBytes", current);
            current = ResponseJson.toJson(payload).getBytes(StandardCharsets.UTF_8).length;
        }
        return current;
    }

    public String render(RetrievalService.TracePathResult result) {
        if (result == null) return "";
        StringBuilder out = new StringBuilder();
        out.append("# trace_path — freshness=").append(result.freshness())
                .append(" — ").append(result.paths().size()).append(" path(s)\n\n");
        if (result.paths().isEmpty()) {
            out.append(emoji("🔴", "[NONE]")).append(" No path found between the given artifacts.\n\n");
        } else {
            for (int i = 0; i < result.paths().size(); i++) {
                List<String> path = result.paths().get(i);
                out.append("## Path ").append(i + 1).append(" (").append(path.size()).append(" nodes)\n");
                for (int j = 0; j < path.size(); j++) {
                    if (j == 0) {
                        out.append("- ").append(path.get(j)).append('\n');
                    } else {
                        // hops is N node-indexed (one per node; hops[0]=entry with linkType=""),
                        // matching RetrievalService.traceHops + the MCP hops payload. Node j's
                        // incoming-edge label is hops[j], NOT hops[j-1] (the prior off-by-one
                        // rendered each node with the previous node's label).
                        String linkType = j < result.hops().size()
                                ? result.hops().get(j).linkType() : "?";
                        out.append("  ").append(arrow()).append(" [").append(linkType).append("] ")
                                .append(path.get(j)).append('\n');
                    }
                }
                out.append('\n');
            }
        }
        if (!result.diagnostics().isEmpty()) {
            out.append("## Diagnostics\n");
            for (String d : result.diagnostics()) {
                out.append("- ").append(d).append('\n');
            }
            out.append('\n');
        }
        return out.toString();
    }

    private String emoji(String emoji, String ascii) {
        return format == ResponseFormat.PLAIN ? ascii : emoji;
    }

    private String arrow() {
        return format == ResponseFormat.PLAIN ? "->" : "→";
    }
}
