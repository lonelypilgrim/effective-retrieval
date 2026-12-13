package io.effective.retrieval.mcp.render;

import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.api.model.structure.CompletenessView;
import io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry;
import io.effective.retrieval.core.runtime.schema.NegativeClaimPostureFold;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.structure.CompletenessPayload;
import io.effective.retrieval.core.runtime.structure.CompletenessViewMapper;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 053 D7: renders {@link RetrievalService.TraverseResult} as
 * markdown or plain text. The JSON projection is produced by
 * {@link #toPayload(RetrievalService.TraverseResult)}; this class projects the same
 * result model to human-readable output for terminal and IDE consumers.
 *
 * <p>Per §V (one service path, two projections): MarkdownRenderer and
 * PlainRenderer share the projection logic; only the symbol table
 * (emoji vs ASCII labels) differs. CLI commands can use the same
 * renderer for {@code --format markdown} and {@code --format plain}.
 */
public final class TraverseRenderer {

    private final ResponseFormat format;

    public TraverseRenderer(ResponseFormat format) {
        this.format = format == null ? ResponseFormat.MARKDOWN : format;
    }

    /**
     * Feature 130 (US4 / T036): the single compact JSON payload for {@code traverse}, shared by the
     * MCP tool and the CLI {@code traverse} command so both surfaces are byte-identical (FR-016).
     * Traverse paths are bare id-sequences ({@code artifactIds}/{@code linkTypes}) with no per-node
     * name/kind/location to project into an {@code ArtifactRef}, so the payload is a plain Map tree
     * that Rules 1 &amp; 3 compact via {@link ResponseJson}. {@code responseSizeBytes} self-reports the
     * emitted compacted byte count (so the embedded size equals what the consumer receives).
     */
    public static Map<String, Object> toPayload(RetrievalService.TraverseResult result) {
        return toPayload(result, null);
    }

    /**
     * Feature 339 — as above, plus the {@code completeness} block immediately before {@code data}.
     *
     * <p>The type scope is read from {@code result.linkTypeFilter()}. It had to become a record component
     * rather than a parameter here: the MCP registration's payload lambda receives only the result, so the
     * request is not in scope at the call site, and defaulting to "all types" there would report OPEN for a
     * walk actually scoped to CLOSED relations — a wrong posture, not a missing one. The cost is the eleven
     * {@code golden326} canonical dumps, which is recorded rather than hidden.
     *
     * @param registry supplies the postures; null omits the posture key.
     */
    public static Map<String, Object> toPayload(RetrievalService.TraverseResult result,
            EdgeTypeRegistry registry) {
        java.util.Set<String> scope = result.linkTypeFilter();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("generationId", "traverse:" + result.freshness());
        Map<String, Object> completeness = CompletenessPayload.of(CompletenessViewMapper.toView(
                result.paths().isEmpty(),
                traverseBounds(result),
                registry == null ? null : NegativeClaimPostureFold.merge(registry,
                        scope == null || scope.isEmpty() ? registry.knownTypes() : scope)));
        if (completeness != null) {
            payload.put("completeness", completeness);
        }
        List<Map<String, Object>> data = new ArrayList<>();
        for (RetrievalService.TraversePath p : result.paths()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("artifactIds", p.artifactIds());
            m.put("linkTypes", p.linkTypes());
            if (p.linkSites() != null) {
                m.put("linkSites", p.linkSites()); // Feature 490 (R6): parallel to linkTypes.
            }
            if (p.linkFields() != null) {
                m.put("linkFields", p.linkFields()); // Feature 529: parallel to linkTypes, {} for an unprojected edge.
            }
            m.put("hopCount", p.hopCount());
            m.put("totalConfidence", p.totalConfidence());
            // Feature 176 (C1): per-hop evidence absorbed from trace_path. Each node carries its
            // sourceLocation + the incoming-edge linkType/linkReason (entry node has empty links).
            // Empty for discovery-mode paths → Rule-1 compaction drops the key → byte-identical drift.
            m.put("hops", hopsPayload(p));
            data.add(m);
        }
        payload.put("data", data);
        // Feature 339 (FR-010): at zero paths the trailing clause is omitted. Saying "complete." over an
        // empty result asserts that nothing was found AND that nothing was missed — the second half is a
        // claim this renderer is in no position to make, and it is the false "showing N of N" that trains
        // an agent to distrust genuine complete answers. N > 0 is unchanged, so only N=0 goldens move.
        payload.put("summary", result.paths().isEmpty() && !result.truncated()
                ? "0 path(s) found."
                : result.paths().size() + " path(s) found; "
                        + (result.truncated() ? "truncated at limit." : "complete."));
        payload.put("followupHandles", List.of());
        payload.put("truncated", result.truncated());
        payload.put("diagnostics", result.diagnostics());
        payload.put("freshness", result.freshness());
        // Feature 254 (FR-001/FR-009): additive whyNot block, emitted ONLY when non-null (i.e. only on a
        // classified empty result). Non-empty payloads omit the key entirely → byte-identical to pre-254.
        if (result.whyNot() != null) {
            io.effective.retrieval.core.runtime.explain.TraverseWhyNot wn = result.whyNot();
            Map<String, Object> whyNot = new LinkedHashMap<>();
            whyNot.put("code", wn.code());
            whyNot.put("message", wn.message());
            whyNot.put("recovery", wn.recovery());
            payload.put("whyNot", whyNot);
        }
        // CG2 (Feature 274, D5/D6): the REVERSE caller-union per-caller maps. Emitted ONLY when non-empty
        // (a polymorphic REVERSE traverse) so FORWARD/non-union payloads stay byte-identical. The Confidence
        // enum is rendered as its name so an agent sees INFERRED vs HEURISTIC per caller (FR-010), and
        // callerVia exposes the overrides/calls reach provenance (RC-006).
        if (!result.callerConfidences().isEmpty()) {
            Map<String, Object> confidences = new LinkedHashMap<>();
            result.callerConfidences().forEach((id, c) -> confidences.put(id, c.name()));
            payload.put("callerConfidences", confidences);
        }
        if (!result.callerVia().isEmpty()) {
            payload.put("callerVia", new LinkedHashMap<>(result.callerVia()));
        }
        payload.put("responseSizeBytes", selfMeasuredSize(payload));
        return payload;
    }

    private static List<CompletenessView.BoundRef> traverseBounds(RetrievalService.TraverseResult result) {
        if (searchBudgetExhausted(result)) {
            return List.of(CompletenessViewMapper.bound("traceNodeBudget", null));
        }
        return result.truncated() ? List.of(CompletenessViewMapper.bound("maxPaths", null)) : List.of();
    }

    private static boolean searchBudgetExhausted(RetrievalService.TraverseResult result) {
        return result.diagnostics().stream().anyMatch(code ->
                code != null && code.startsWith("trace.search_budget_exhausted"));
    }

    /**
     * Feature 176 (C1): node-indexed per-hop evidence for a target-mode (path-query) traverse path,
     * reproducing the former {@code trace_path} hop shape — {@code artifactId} + {@code sourceLocation}
     * + the incoming-edge {@code linkType}/{@code linkReason} (entry node has no incoming edge, so its
     * link fields are blank and Rule-1-compacted away). Returns an EMPTY list for discovery-mode paths
     * (no {@code sourceLocations} populated) so the {@code hops} key is dropped and discovery payloads
     * stay byte-identical to pre-176.
     */
    private static List<Map<String, Object>> hopsPayload(RetrievalService.TraversePath p) {
        List<String> locations = p.sourceLocations();
        if (locations.isEmpty()) {
            return List.of();
        }
        List<Map<String, Object>> hops = new ArrayList<>();
        for (int i = 0; i < p.artifactIds().size(); i++) {
            Map<String, Object> hop = new LinkedHashMap<>();
            hop.put("artifactId", p.artifactIds().get(i));
            hop.put("sourceLocation", i < locations.size() ? locations.get(i) : "");
            // Edge k links node k → node k+1, so node j's INCOMING edge is index j-1 (entry node j=0
            // has none). This mirrors RetrievalService.traceHops' node-indexed link labelling.
            String linkType = i == 0 || (i - 1) >= p.linkTypes().size() ? "" : p.linkTypes().get(i - 1);
            String linkReason = i == 0 || (i - 1) >= p.linkReasons().size() ? "" : p.linkReasons().get(i - 1);
            if (!linkType.isBlank()) {
                hop.put("linkType", linkType);
            }
            if (!linkReason.isBlank()) {
                hop.put("linkReason", linkReason);
            }
            // Feature 529: the incoming edge's served fields, on a hop whose edge projected.
            Map<String, Object> fields = i == 0 || p.linkFields() == null || (i - 1) >= p.linkFields().size()
                    ? Map.of() : p.linkFields().get(i - 1);
            if (!fields.isEmpty()) {
                hop.put("linkFields", fields);
            }
            hops.add(hop);
        }
        return hops;
    }

    /**
     * Self-referential fixed-point size: {@code responseSizeBytes} must equal the byte length of the
     * compacted payload that actually embeds it. Iterate until the count stabilizes (the digit-count
     * of the size can change the size by one or two bytes).
     */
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

    public String render(RetrievalService.TraverseResult result) {
        if (result == null) return "";
        StringBuilder out = new StringBuilder();
        appendHeader(out, result);
        appendPaths(out, result.paths(), result.whyNot());
        appendFooter(out, result);
        return out.toString();
    }

    private void appendHeader(StringBuilder out, RetrievalService.TraverseResult result) {
        out.append("# traverse — freshness=").append(result.freshness())
                .append(" — ").append(result.paths().size()).append(" path(s)");
        if (result.truncated()) out.append(" (truncated)");
        out.append("\n\n");
    }

    private void appendPaths(StringBuilder out, List<RetrievalService.TraversePath> paths,
                             io.effective.retrieval.core.runtime.explain.TraverseWhyNot whyNot) {
        if (paths.isEmpty()) {
            // Feature 254 (FR-001): when a classified whyNot is present, REPLACE the generic empty-path
            // hint with the actionable message + recovery (markdown↔JSON parity).
            if (whyNot != null) {
                out.append(emoji("🔴", "[NONE]")).append(" No paths found — ").append(whyNot.message())
                        .append("\n\n").append(followUpHint()).append(' ').append(whyNot.recovery())
                        .append("\n\n");
                return;
            }
            out.append(emoji("🔴", "[NONE]"))
                    .append(" No paths found. Try increasing maxDepth or relaxing linkTypeFilter.\n\n");
            return;
        }
        for (int i = 0; i < paths.size(); i++) {
            RetrievalService.TraversePath p = paths.get(i);
            ConfidenceBand band = ConfidenceBand.fromScore(p.totalConfidence());
            out.append("## Path ").append(i + 1).append(": ")
                    .append(symbol(band)).append(" confidence=")
                    .append(String.format(java.util.Locale.ROOT, "%.2f", p.totalConfidence()))
                    .append(" (").append(p.hopCount()).append(" hop").append(p.hopCount() == 1 ? "" : "s").append(")\n");
            for (int j = 0; j < p.artifactIds().size(); j++) {
                if (j == 0) {
                    out.append("- ").append(p.artifactIds().get(j)).append("\n");
                } else {
                    String linkType = j - 1 < p.linkTypes().size() ? p.linkTypes().get(j - 1) : "?";
                    out.append("  ").append(arrow()).append(" [")
                            .append(linkType).append("] ")
                            .append(p.artifactIds().get(j)).append("\n");
                }
            }
            out.append('\n');
        }
    }

    private void appendFooter(StringBuilder out, RetrievalService.TraverseResult result) {
        if (!result.diagnostics().isEmpty()) {
            out.append("## Diagnostics\n");
            for (String d : result.diagnostics()) {
                out.append("- ").append(d).append('\n');
            }
            out.append('\n');
        }
        if (searchBudgetExhausted(result)) {
            out.append(followUpHint()).append(" Search budget exhausted. Lower maxDepth or narrow the link scope.\n");
        } else if (result.truncated()) {
            out.append(followUpHint()).append(" Result truncated; re-issue with larger maxPaths to see more.\n");
        }
    }

    private String symbol(ConfidenceBand band) {
        return format == ResponseFormat.PLAIN ? band.ascii() : band.emoji();
    }

    private String emoji(String emoji, String ascii) {
        return format == ResponseFormat.PLAIN ? ascii : emoji;
    }

    private String arrow() {
        return format == ResponseFormat.PLAIN ? "->" : "→";
    }

    private String followUpHint() {
        return format == ResponseFormat.PLAIN ? "Next:" : "💡 Next:";
    }
}
