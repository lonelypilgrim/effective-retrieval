package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.ContinuationMetadata;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.FlowDataStore;
import io.effective.retrieval.core.api.model.FlowExplanationResult;
import io.effective.retrieval.core.api.model.FlowStep;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.PageInfo;
import io.effective.retrieval.core.api.model.ResponseConfidence;
import io.effective.retrieval.core.api.model.structure.UncertaintyView;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult;
import io.effective.retrieval.core.runtime.trace.TraceHop;
import io.effective.retrieval.core.runtime.trace.TraceResponseEnvelope;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Feature 197 (plan D2) — the canonical deterministic test serializer: EVERY field, maps KEY-SORTED
 * (via {@link TreeMap}), explicit {@code null} markers. The single byte-compare referee for the
 * parity suites, the semantics pins, and the committed {@code golden197/} goldens.
 *
 * <p>NOT raw Jackson over the live records: diagnostic {@code details} are {@code Map.of(...)} maps
 * whose iteration order re-seeds per JVM ({@code SALT32L}, the 188/row-025 lesson) — raw
 * serialization would flake committed goldens across JVM starts.
 */
final class Canonical197 {
    private Canonical197() {
    }

    // ------------------------------------------------------------------ flow

    static String flow(FlowExplanationResult result) {
        StringBuilder sb = new StringBuilder();
        sb.append("entryArtifactId=").append(result.entryArtifactId()).append('\n');
        sb.append("generationId=").append(result.generationId()).append('\n');
        sb.append("freshnessState=").append(result.freshnessState()).append('\n');
        sb.append("summary=").append(result.summary()).append('\n');
        for (int i = 0; i < result.steps().size(); i++) {
            step(sb, "steps[" + i + "].", result.steps().get(i));
        }
        continuation(sb, "continuation", result.continuation());
        diagnostics(sb, result.diagnostics());
        responseConfidence(sb, result.responseConfidence());
        for (int i = 0; i < result.dataStoresReached().size(); i++) {
            FlowDataStore store = result.dataStoresReached().get(i);
            String p = "dataStoresReached[" + i + "].";
            sb.append(p).append("artifactId=").append(store.artifactId()).append('\n');
            sb.append(p).append("name=").append(store.name()).append('\n');
            sb.append(p).append("kind=").append(store.kind()).append('\n');
            sb.append(p).append("accessMode=").append(store.accessMode()).append('\n');
        }
        return sb.toString();
    }

    private static void step(StringBuilder sb, String p, FlowStep step) {
        sb.append(p).append("order=").append(step.order()).append('\n');
        sb.append(p).append("distance=").append(step.distance()).append('\n');
        sb.append(p).append("sourceArtifactId=").append(step.sourceArtifactId()).append('\n');
        sb.append(p).append("artifactId=").append(step.artifactId()).append('\n');
        sb.append(p).append("artifactKind=").append(step.artifactKind()).append('\n');
        sb.append(p).append("displayName=").append(step.displayName()).append('\n');
        sb.append(p).append("qualifiedName=").append(step.qualifiedName()).append('\n');
        sb.append(p).append("architecturalRole=").append(step.architecturalRole()).append('\n');
        sb.append(p).append("linkId=").append(step.linkId()).append('\n');
        sb.append(p).append("linkType=").append(step.linkType()).append('\n');
        sb.append(p).append("confidence=").append(step.confidence()).append('\n');
        sb.append(p).append("confidenceWeight=").append(Double.toString(step.confidenceWeight())).append('\n');
        sb.append(p).append("reason=").append(step.reason()).append('\n');
        sb.append(p).append("producer=").append(step.producer()).append('\n');
        sb.append(p).append("generationId=").append(step.generationId()).append('\n');
        sb.append(p).append("sourceLocation=").append(step.sourceLocation()).append('\n');
        evidence(sb, p, step.evidence());
        sb.append(p).append("accessMode=").append(step.accessMode()).append('\n');
    }

    // ------------------------------------------------------------------ impact

    static String impact(ImpactResult result) {
        StringBuilder sb = new StringBuilder();
        sb.append("originArtifactId=").append(result.originArtifactId()).append('\n');
        sb.append(hops("impacted", result.impacted()));
        sb.append("freshnessState=").append(result.freshnessState()).append('\n');
        continuation(sb, "continuation", result.continuation());
        diagnostics(sb, result.diagnostics());
        responseConfidence(sb, result.responseConfidence());
        pageInfo(sb, result.pageInfo());
        uncertainty(sb, result.uncertainty());
        return sb.toString();
    }

    /** Canonical rendering of a hop list alone (the per-hop oracle compare unit). */
    static String hops(String label, List<ImpactHop> hops) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < hops.size(); i++) {
            ImpactHop hop = hops.get(i);
            String p = label + "[" + i + "].";
            sb.append(p).append("artifactId=").append(hop.artifactId()).append('\n');
            sb.append(p).append("artifactKind=").append(hop.artifactKind()).append('\n');
            sb.append(p).append("name=").append(hop.name()).append('\n');
            sb.append(p).append("hopDistance=").append(hop.hopDistance()).append('\n');
            sb.append(p).append("linkType=").append(hop.linkType()).append('\n');
            sb.append(p).append("sourceLocation=").append(hop.sourceLocation()).append('\n');
            sb.append(p).append("confidence=").append(hop.confidence()).append('\n');
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ trace_boundary_flow rider

    static String trace(EntrypointTraceResult result) {
        StringBuilder sb = new StringBuilder();
        TraceResponseEnvelope envelope = result.envelope();
        sb.append("envelope.subject=").append(envelope.subject()).append('\n');
        sb.append("envelope.maxDepth=").append(envelope.maxDepth()).append('\n');
        sb.append("envelope.maxResults=").append(envelope.maxResults()).append('\n');
        continuation(sb, "envelope.continuation", envelope.continuation());
        sb.append("envelope.truncated=").append(envelope.truncated()).append('\n');
        sb.append("envelope.responseConfidence.highest=")
                .append(envelope.responseConfidence().highest()).append('\n');
        sb.append("envelope.responseConfidence.lowest=")
                .append(envelope.responseConfidence().lowest()).append('\n');
        sb.append("envelope.responseConfidence.countsByBand=")
                .append(new TreeMap<>(envelope.responseConfidence().countsByBand())).append('\n');
        sb.append("envelope.freshnessState=").append(envelope.freshnessState()).append('\n');
        diagnostics(sb, envelope.diagnostics());
        pageInfo(sb, envelope.pageInfo());
        for (int i = 0; i < result.candidates().size(); i++) {
            EntrypointTraceResult.EntrypointCandidate candidate = result.candidates().get(i);
            String p = "candidates[" + i + "].";
            sb.append(p).append("artifactId=").append(candidate.artifactId()).append('\n');
            sb.append(p).append("kind=").append(candidate.kind()).append('\n');
            sb.append(p).append("matchedString=").append(candidate.matchedString()).append('\n');
            sb.append(p).append("specificityRank=").append(candidate.specificityRank()).append('\n');
            sb.append(p).append("specificityReason=").append(candidate.specificityReason()).append('\n');
            sb.append(p).append("httpMethods=").append(candidate.httpMethods()).append('\n');
            traceHop(sb, p + "handler.", candidate.handler());
            sb.append(p).append("unresolvedReason=").append(candidate.unresolvedReason()).append('\n');
        }
        traceHops(sb, "downstreamCalls", result.downstreamCalls());
        traceHops(sb, "tables", result.tables());
        traceHops(sb, "tests", result.tests());
        return sb.toString();
    }

    private static void traceHops(StringBuilder sb, String label, List<TraceHop> hops) {
        for (int i = 0; i < hops.size(); i++) {
            traceHop(sb, label + "[" + i + "].", hops.get(i));
        }
    }

    private static void traceHop(StringBuilder sb, String p, TraceHop hop) {
        if (hop == null) {
            sb.append(p).append("null=true\n");
            return;
        }
        sb.append(p).append("artifactId=").append(hop.artifactId()).append('\n');
        sb.append(p).append("kind=").append(hop.kind()).append('\n');
        sb.append(p).append("linkType=").append(hop.linkType()).append('\n');
        sb.append(p).append("producer=").append(hop.producer()).append('\n');
        sb.append(p).append("sourcePath=").append(hop.sourcePath()).append('\n');
        sb.append(p).append("sourceLine=").append(hop.sourceLine()).append('\n');
        sb.append(p).append("sourceLineEnd=").append(hop.sourceLineEnd()).append('\n');
        sb.append(p).append("reason=").append(hop.reason()).append('\n');
        sb.append(p).append("confidence=").append(hop.confidence()).append('\n');
    }

    // ------------------------------------------------------------------ shared fragments

    private static void diagnostics(StringBuilder sb, List<Diagnostic> diagnostics) {
        for (int i = 0; i < diagnostics.size(); i++) {
            Diagnostic diagnostic = diagnostics.get(i);
            String p = "diagnostics[" + i + "].";
            sb.append(p).append("code=").append(diagnostic.code()).append('\n');
            sb.append(p).append("severity=").append(diagnostic.severity()).append('\n');
            sb.append(p).append("message=").append(diagnostic.message()).append('\n');
            sb.append(p).append("affectedArtifactIds=").append(diagnostic.affectedArtifactIds()).append('\n');
            sb.append(p).append("sourceLocation=").append(diagnostic.sourceLocation()).append('\n');
            evidence(sb, p, diagnostic.evidence());
            sb.append(p).append("recommendedAction=").append(diagnostic.recommendedAction()).append('\n');
            sb.append(p).append("generationId=").append(diagnostic.generationId()).append('\n');
            sb.append(p).append("producer=").append(diagnostic.producer()).append('\n');
            sb.append(p).append("details=").append(sortedMap(diagnostic.details())).append('\n');
        }
    }

    private static void evidence(StringBuilder sb, String parent, List<Evidence> evidence) {
        for (int i = 0; i < evidence.size(); i++) {
            Evidence item = evidence.get(i);
            String p = parent + "evidence[" + i + "].";
            sb.append(p).append("producer=").append(item.producer()).append('\n');
            sb.append(p).append("sourcePath=").append(item.sourcePath()).append('\n');
            sb.append(p).append("lineStart=").append(item.lineStart()).append('\n');
            sb.append(p).append("lineEnd=").append(item.lineEnd()).append('\n');
            sb.append(p).append("snippet=").append(item.snippet()).append('\n');
            sb.append(p).append("reason=").append(item.reason()).append('\n');
            sb.append(p).append("confidence=").append(item.confidence()).append('\n');
            // Feature 338: emitted ONLY when the producer stated a precision. This flattener is the
            // single evidence-payload oracle in the whole golden estate — every other family
            // (golden196, golden326, golden329, golden197/impact-*, trace-rider) is structurally
            // blind to evidence payload — so it is also the only place a "wrote null instead of
            // omitting" defect can be caught. Writing `precision=null` unconditionally here is
            // exactly the TQ-004c sabotage, and it must turn these goldens red.
            if (item.precision() != null) {
                sb.append(p).append("precision=").append(item.precision()).append('\n');
            }
        }
    }

    private static void continuation(StringBuilder sb, String label, ContinuationMetadata continuation) {
        if (continuation == null) {
            sb.append(label).append("=null\n");
            return;
        }
        sb.append(label).append(".cursor=").append(continuation.cursor()).append('\n');
        sb.append(label).append(".offset=").append(continuation.offset()).append('\n');
        sb.append(label).append(".followupQuery=").append(continuation.followupQuery()).append('\n');
        sb.append(label).append(".narrowingHints=").append(continuation.narrowingHints()).append('\n');
        sb.append(label).append(".hasMore=").append(continuation.hasMore()).append('\n');
        sb.append(label).append(".diagnostics=").append(continuation.diagnostics()).append('\n');
    }

    private static void responseConfidence(StringBuilder sb, ResponseConfidence confidence) {
        if (confidence == null) {
            sb.append("responseConfidence=null\n");
            return;
        }
        sb.append("responseConfidence.highest=").append(confidence.highest()).append('\n');
        sb.append("responseConfidence.lowest=").append(confidence.lowest()).append('\n');
        sb.append("responseConfidence.countsByBand=").append(new TreeMap<>(confidence.countsByBand()))
                .append('\n');
    }

    private static void pageInfo(StringBuilder sb, PageInfo page) {
        if (page == null) {
            sb.append("pageInfo=null\n");
            return;
        }
        sb.append("pageInfo.total=").append(page.total()).append('\n');
        sb.append("pageInfo.returned=").append(page.returned()).append('\n');
        sb.append("pageInfo.hasMore=").append(page.hasMore()).append('\n');
        sb.append("pageInfo.omittedCount=").append(page.omittedCount()).append('\n');
        sb.append("pageInfo.cursor=").append(page.cursor()).append('\n');
        sb.append("pageInfo.byteEstimate=").append(page.byteEstimate()).append('\n');
        sb.append("pageInfo.tokenEstimate=").append(page.tokenEstimate()).append('\n');
    }

    private static void uncertainty(StringBuilder sb, UncertaintyView view) {
        if (view == null) {
            sb.append("uncertainty=null\n");
            return;
        }
        sb.append("uncertainty.clean=").append(view.clean()).append('\n');
        sb.append("uncertainty.heuristicLinkCount=").append(view.heuristicLinkCount()).append('\n');
        sb.append("uncertainty.inferredLinkCount=").append(view.inferredLinkCount()).append('\n');
        for (int i = 0; i < view.heuristicLinks().size(); i++) {
            UncertaintyView.Link link = view.heuristicLinks().get(i);
            String p = "uncertainty.heuristicLinks[" + i + "].";
            sb.append(p).append("from=").append(link.from()).append('\n');
            sb.append(p).append("to=").append(link.to()).append('\n');
            sb.append(p).append("reason=").append(link.reason()).append('\n');
        }
        for (int i = 0; i < view.unpinnedCalls().size(); i++) {
            UncertaintyView.UnpinnedCall call = view.unpinnedCalls().get(i);
            String p = "uncertainty.unpinnedCalls[" + i + "].";
            sb.append(p).append("from=").append(call.from()).append('\n');
            sb.append(p).append("to=").append(call.to()).append('\n');
            sb.append(p).append("reason=").append(call.reason()).append('\n');
            sb.append(p).append("candidateCount=").append(call.candidateCount()).append('\n');
        }
        sb.append("uncertainty.interfaceDispatchCount=").append(view.interfaceDispatchCount()).append('\n');
        sb.append("uncertainty.reasonSummary=").append(view.reasonSummary()).append('\n');
        sb.append("uncertainty.truncated=").append(view.truncated()).append('\n');
        sb.append("uncertainty.omittedCount=").append(view.omittedCount()).append('\n');
        sb.append("uncertainty.followupHandle=").append(view.followupHandle()).append('\n');
        sb.append("uncertainty.note=").append(view.note()).append('\n');
    }

    private static String sortedMap(Map<String, Object> map) {
        return new TreeMap<>(map).toString();
    }
}
