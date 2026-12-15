package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.api.model.FlowExplanationQuery;
import io.effective.retrieval.core.api.model.FlowExplanationResult;
import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.context.EvidenceRecord;
import io.effective.retrieval.core.runtime.explain.ExplainRelatedFormatter;
import io.effective.retrieval.core.runtime.explain.ExplainRelatedRequest;
import io.effective.retrieval.core.runtime.explain.ProofHop;
import io.effective.retrieval.core.runtime.explain.ProofPath;
import io.effective.retrieval.core.runtime.explain.ProofTrace;
import io.effective.retrieval.core.api.model.structure.CompletenessView;
import io.effective.retrieval.core.runtime.explain.WhyNot;
import io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry;
import io.effective.retrieval.core.runtime.schema.NegativeClaimPostureFold;
import io.effective.retrieval.core.runtime.structure.CompletenessPayload;
import io.effective.retrieval.core.runtime.structure.CompletenessViewMapper;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * Feature 182 — {@code explain_related} REPLACES {@code explain_flow} (rename + generalize, pre-public
 * waiver). With {@code to}, it returns a hop-by-hop proof trace with per-hop file:line evidence + honest
 * why-not (the {@link ExplainRelatedFormatter} over reused 176 traversal). With NO {@code to}, it
 * reproduces the prior {@code explain_flow} forward-flow behavior verbatim (FR-004 / SC-007) by carrying
 * the former {@link ExplainFlowTool#toPayload(FlowExplanationResult)} shape forward. Advanced tier.
 */
public class ExplainRelatedTool {

    private final McpRetrievalFacade facade;

    public ExplainRelatedTool(McpRetrievalFacade facade) {
        this.facade = Objects.requireNonNull(facade, "facade");
    }

    public String name() {
        return "explain_related";
    }

    public PluginToolDescriptor descriptor() {
        return new PluginToolDescriptor("explain_related",
                // Feature 177 (FR-001): one discriminating sentence (explain/relate keywords).
                "Explain how one artifact relates to another as a hop-by-hop proof trace with per-hop "
                        + "file:line evidence and confidence, or (with no to) the forward flow from one entry.",
                "mcp/tools/explain_related.schema.json", "mcp/tools/explain_related.schema.json",
                65536, "FAST", List.of(), List.of("flow-explanation", "mcp-bounded-response"),
                "SUPPORTED", "");
    }

    /**
     * Returns one of: an invalid_parameters Map (blank {@code from}); a {@link ProofTrace} (when
     * {@code to} is present); or a {@link FlowExplanationResult} (forward-flow special case, no
     * {@code to}). The MCP dispatch renders/serializes by result type.
     */
    public Object handle(Map<String, Object> input) {
        Map<String, Object> values = input == null ? Map.of() : input;
        String from = string(values, "from");
        if (from == null || from.isBlank()) {
            return invalidParameters("from is required.");
        }
        String to = string(values, "to");
        String style = style(values);
        if (!ExplainRelatedRequest.STYLE_PROOF.equals(style)
                && !ExplainRelatedRequest.STYLE_SUMMARY.equals(style)) {
            return invalidParameters("style must be one of: proof, summary (was '" + style + "').");
        }
        if (to == null || to.isBlank()) {
            // Forward-flow special case (FR-004): reuse the unchanged FlowRunner path verbatim.
            RetrievalControls defaults = RetrievalControls.defaults();
            RetrievalControls controls = new RetrievalControls(
                    defaults.minScore(),
                    defaults.maxResults(),
                    defaults.maxResponseSize(),
                    defaults.maxHops(),
                    integer(values, "maxDepth", defaults.maxDepth()),
                    defaults.bm25MaxCandidates(),
                    defaults.includeLowConfidence(),
                    stringSet(values, "allowedLinkTypes"),
                    Set.of());
            return facade.explainFlow(new FlowExplanationQuery(from, controls, Set.of(), null));
        }
        Object scope = values.getOrDefault("allowedLinkTypes", List.of());
        if (!(scope instanceof List<?> names)) {
            return invalidParameters("allowedLinkTypes must be an array of strings.");
        }
        Set<String> types;
        try {
            types = ExplainRelatedRequest.normalizeScope(names);
        } catch (IllegalArgumentException ex) {
            return invalidParameters(ex.getMessage());
        }
        ExplainRelatedRequest request = new ExplainRelatedRequest(from, to, style,
                integer(values, "maxPaths", 0), integer(values, "maxDepth", 0), string(values, "direction"), types);
        try {
            return facade.explainRelated(request);
        } catch (ExplainRelatedFormatter.InvalidInputException ex) {
            return invalidParameters(ex.getMessage());
        }
    }

    /**
     * Feature 182 — the proof-trace JSON payload with the two {@code style} projections (R5): one
     * computation, two views. {@code proof} emits the full {@code paths} + {@code evidencePacket};
     * {@code summary} omits the {@code evidencePacket} and the per-hop {@code evidenceRefs}. The forward-
     * flow ({@code FlowExplanationResult}) case carries the former {@code explain_flow} payload verbatim.
     */
    public static Map<String, Object> toPayload(ProofTrace trace) {
        return toPayload(trace, null);
    }

    /**
     * Feature 339 — as above, plus the {@code completeness} block immediately before {@code paths}.
     *
     * <p>Fold the types requested even when no path was found. An unscoped walk retains the
     * full-registry posture. Unknown names keep a scoped result open.
     */
    public static Map<String, Object> toPayload(ProofTrace trace, EdgeTypeRegistry registry) {
        boolean summary = ExplainRelatedRequest.STYLE_SUMMARY.equals(trace.style());
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("from", trace.from());
        payload.put("to", trace.to());
        payload.put("generationId", trace.generationId());
        payload.put("freshness", trace.freshness());
        payload.put("style", trace.style());
        if (!trace.allowedLinkTypes().isEmpty()) {
            payload.put("allowedLinkTypes", trace.allowedLinkTypes().stream().sorted().toList());
        }

        Map<String, Object> completeness = CompletenessPayload.of(CompletenessViewMapper.toView(
                trace.paths().isEmpty(),
                explainRelatedBounds(trace),
                registry == null ? null : NegativeClaimPostureFold.merge(registry,
                        trace.allowedLinkTypes().isEmpty() ? registry.knownTypes() : trace.allowedLinkTypes())));
        if (completeness != null) {
            payload.put("completeness", completeness);
        }

        List<Map<String, Object>> paths = new ArrayList<>();
        for (ProofPath path : trace.paths()) {
            Map<String, Object> p = new LinkedHashMap<>();
            List<Map<String, Object>> hops = new ArrayList<>();
            for (ProofHop hop : path.hops()) {
                Map<String, Object> h = new LinkedHashMap<>();
                h.put("sourceId", hop.sourceId());
                h.put("linkType", hop.linkType());
                h.put("targetId", hop.targetId());
                if (hop.reversed()) {
                    // Feature 530 (FR-007): only on a hop crossed against its link; absent otherwise (FR-011).
                    h.put("reversed", true);
                }
                h.put("confidence", hop.confidence());
                h.put("edgeTypeDescription", hop.edgeTypeDescription());
                h.put("edgeConfidenceClass", hop.edgeConfidenceClass());
                h.put("registryMiss", hop.registryMiss());
                // Feature 343 (FR-008): echo the two calls-facet keys on the SERVED payload. Emitted only
                // when the hop actually carries them, so a non-`calls` hop and a pre-343 unlabelled hop
                // stay byte-identical to the previous payload — and, critically, no hop is ever OMITTED:
                // explain_related proves relatedness, so a `may` or `method-ref` proving hop must survive
                // the default walk that impact and expansion would have dropped it from.
                if (hop.invocationForm() != null) {
                    h.put("invocationForm", hop.invocationForm());
                }
                if (hop.targetResolution() != null) {
                    h.put("targetResolution", hop.targetResolution());
                }
                if (hop.linkSites() != null) {
                    h.put("linkSites", hop.linkSites()); // Feature 490 (R6): only on a hop whose link has sites.
                }
                if (hop.linkFields() != null) {
                    h.put("linkFields", hop.linkFields()); // Feature 529: only on a hop whose link has served fields.
                }
                if (!summary) {
                    h.put("evidenceRefs", hop.evidenceRefs());
                }
                hops.add(h);
            }
            p.put("hops", hops);
            p.put("pathLength", path.pathLength());
            p.put("aggregateBand", path.aggregateBand());
            p.put("confidenceMix", new LinkedHashMap<>(path.confidenceMix()));
            p.put("confidenceWeight", path.confidenceWeight());
            paths.add(p);
        }
        payload.put("paths", paths);

        if (trace.whyNot() != null) {
            payload.put("whyNot", whyNotPayload(trace.whyNot()));
        }
        if (!summary) {
            List<Map<String, Object>> packet = new ArrayList<>();
            for (EvidenceRecord rec : trace.evidencePacket()) {
                Map<String, Object> e = new LinkedHashMap<>();
                e.put("id", rec.id());
                e.put("artifactId", rec.artifactId());
                e.put("sourcePath", rec.sourcePath());
                e.put("lineStart", rec.lineStart());
                e.put("lineEnd", rec.lineEnd());
                e.put("reason", rec.reason());
                e.put("confidence", rec.confidence());
                e.put("producer", rec.producer());
                if (rec.precision() != null) {
                    e.put("precision", rec.precision());
                }
                packet.add(e);
            }
            payload.put("evidencePacket", packet);
        }
        payload.put("truncated", trace.truncated());
        payload.put("diagnostics", trace.diagnostics());
        return payload;
    }

    /**
     * Feature 339 (SC-008a) — the bounds that cut this response.
     *
     * <p><strong>The zero-path case must be read from {@code whyNot}, never from {@code truncated}.</strong>
     * Every zero-path return is built by {@code ExplainRelatedFormatter.whyNotTrace}, which hardcodes
     * {@code truncated = false}; only the non-empty branch propagates the real flag. A flag-based check
     * here would report a budget-exhausted search as a plain empty result — an unearned negative, and
     * exactly the defect this feature exists to remove.
     */
    private static List<CompletenessView.BoundRef> explainRelatedBounds(ProofTrace trace) {
        WhyNot whyNot = trace.whyNot();
        if (trace.diagnostics().contains("trace.search_budget_exhausted")
                || whyNot != null && (WhyNot.SEARCH_BUDGET_EXHAUSTED.equals(whyNot.reason())
                        || Boolean.TRUE.equals(whyNot.budgetExhausted()))) {
            return List.of(CompletenessViewMapper.bound("traceNodeBudget", null));
        }
        return trace.truncated() ? List.of(CompletenessViewMapper.bound("maxPaths", null)) : List.of();
    }

    private static Map<String, Object> whyNotPayload(WhyNot whyNot) {
        Map<String, Object> w = new LinkedHashMap<>();
        w.put("reason", whyNot.reason());
        w.put("message", whyNot.message());
        w.put("from", whyNot.from());
        w.put("to", whyNot.to());
        w.put("searchedDepth", whyNot.searchedDepth());
        w.put("budgetExhausted", whyNot.budgetExhausted());
        return w;
    }

    private static Map<String, Object> invalidParameters(String message) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("error", "invalid_parameters");
        payload.put("message", message);
        payload.put("tool", "explain_related");
        return payload;
    }

    private static String style(Map<String, Object> values) {
        String style = string(values, "style");
        return style == null || style.isBlank() ? ExplainRelatedRequest.STYLE_PROOF : style;
    }

    private static String string(Map<String, Object> values, String key) {
        Object value = values.get(key);
        return value == null ? null : String.valueOf(value);
    }

    private static int integer(Map<String, Object> values, String key, int fallback) {
        Object value = values.get(key);
        if (value instanceof Number number) {
            return number.intValue();
        }
        return value == null || String.valueOf(value).isBlank() ? fallback : Integer.parseInt(String.valueOf(value));
    }

    private static Set<String> stringSet(Map<String, Object> values, String key) {
        Object value = values.get(key);
        if (value == null) {
            return Set.of();
        }
        TreeSet<String> result = new TreeSet<>();
        if (value instanceof Collection<?> collection) {
            for (Object item : collection) {
                if (item != null && !String.valueOf(item).isBlank()) {
                    result.add(String.valueOf(item).trim());
                }
            }
        } else if (!String.valueOf(value).isBlank()) {
            for (String item : String.valueOf(value).split(",")) {
                if (!item.isBlank()) {
                    result.add(item.trim());
                }
            }
        }
        return Set.copyOf(result);
    }
}
