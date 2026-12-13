package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.api.model.ContinuationMetadata;
import io.effective.retrieval.core.api.model.FlowDataStore;
import io.effective.retrieval.core.api.model.FlowExplanationResult;
import io.effective.retrieval.core.api.model.FlowStep;
import io.effective.retrieval.core.api.model.ResponseConfidence;
import io.effective.retrieval.core.api.output.ArtifactRefFactory;
import io.effective.retrieval.core.api.output.DiagnosticCompactor;
import io.effective.retrieval.core.api.output.EvidenceSummary;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 182 — the {@code explain_flow} MCP tool was REPLACED by {@code explain_related}
 * ({@link ExplainRelatedTool}, pre-public waiver). This class is retained ONLY as the shared
 * forward-flow JSON serializer: {@link #toPayload(FlowExplanationResult)} carries the former
 * {@code explain_flow} payload shape forward verbatim so the no-{@code to} {@code explain_related}
 * special case is byte-identical to the prior behavior (FR-004 / SC-007). It is no longer registered as
 * a tool and exposes no descriptor/handler.
 */
public final class ExplainFlowTool {

    private ExplainFlowTool() {
    }

    /**
     * Feature 130 US2 (T028): the compact JSON payload for the forward-flow narration. Each flow step's
     * artifact identity is the uniform {@link ArtifactRefFactory} reference built from the step's flat
     * {@code sourceLocation} string, with the flow-specific fields appended.
     */
    public static Map<String, Object> toPayload(FlowExplanationResult result) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("entryArtifactId", result.entryArtifactId());
        payload.put("generationId", result.generationId());
        payload.put("freshnessState", result.freshnessState() == null ? null : result.freshnessState().name());
        payload.put("summary", result.summary());

        List<Map<String, Object>> steps = new ArrayList<>();
        for (FlowStep step : result.steps()) {
            Map<String, Object> s = ArtifactRefFactory.compactRefFromSourceLocation(
                    step.artifactId(), step.displayName(), step.qualifiedName(), step.artifactKind(),
                    step.sourceLocation(), step.confidence());
            s.put("order", step.order());
            s.put("distance", step.distance());
            s.put("sourceArtifactId", step.sourceArtifactId());
            s.put("architecturalRole", step.architecturalRole());
            s.put("linkId", step.linkId());
            s.put("linkType", step.linkType());
            s.put("confidenceWeight", step.confidenceWeight());
            s.put("reason", step.reason());
            s.put("producer", step.producer());
            s.put("stepGenerationId", step.generationId());
            s.put("accessMode", step.accessMode());
            Map<String, Object> evidence = EvidenceSummary.of(step.evidence());
            if (evidence != null) {
                s.put("evidence", evidence);
            }
            steps.add(s);
        }
        payload.put("steps", steps);

        ContinuationMetadata cont = result.continuation();
        if (cont != null) {
            Map<String, Object> c = new LinkedHashMap<>();
            c.put("cursor", cont.cursor());
            c.put("offset", cont.offset());
            c.put("followupQuery", cont.followupQuery());
            c.put("narrowingHints", cont.narrowingHints());
            c.put("hasMore", cont.hasMore());
            c.put("diagnostics", cont.diagnostics());
            payload.put("continuation", c);
        }

        payload.put("diagnostics", DiagnosticCompactor.compact(result.diagnostics()));

        ResponseConfidence rc = result.responseConfidence();
        Map<String, Object> confidence = new LinkedHashMap<>();
        confidence.put("highest", rc.highest() == null ? null : rc.highest().name());
        confidence.put("lowest", rc.lowest() == null ? null : rc.lowest().name());
        confidence.put("countsByBand", rc.countsByBand());
        payload.put("responseConfidence", confidence);

        List<Map<String, Object>> stores = new ArrayList<>();
        for (FlowDataStore store : result.dataStoresReached()) {
            Map<String, Object> ds = new LinkedHashMap<>();
            ds.put("id", store.artifactId());
            ds.put("name", store.name());
            ds.put("kind", store.kind());
            ds.put("accessMode", store.accessMode());
            stores.add(ds);
        }
        payload.put("dataStoresReached", stores);
        return payload;
    }
}
