package io.effective.retrieval.plugin.ofbiz;

import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DatabaseTableIdentity;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.sdk.FilePatternSelector;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Feature 256 — the OFBiz {@code LinkExtractor} (Java AST side; plan §5; the #247 divergence).
 * Activation-gates FIRST (empty discovery → {@code List.of()}, no AST walk), then re-runs the
 * shared {@link OfbizDelegatorScanner} over the SAME {@link OfbizModel} to emit {@code reads}/
 * {@code writes} HEURISTIC links + the budgeted diagnostics ({@code unresolved_entity_name},
 * {@code entity_not_modeled}, {@code reduced_precision}). The XML declaration phase owns
 * {@code view_entity_skipped}; the Java leg suppresses a known-view call WITHOUT re-emitting (T093).
 */
public final class OfbizDelegatorLinkExtractor implements LinkExtractor {

    @Override
    public List<Link> extract(LinkContext context) {
        ProjectProfile profile = context.projectProfile();
        Path projectRoot = profile.projectRoot();
        FilePatternSelector selector =
                OfbizEntityModelExtractor.resolveSelector(profile, context::emit);
        OfbizModel model = OfbizEntityDiscovery.discover(projectRoot, selector, context::accepts);

        // FR-011 / SC-008 activation gate: empty discovery → NO AST walk, emit nothing.
        if (model.isEmpty()) {
            return List.of();
        }

        String generationId = OfbizEntityModelExtractor.generationId(profile);

        // Budget the three fan-out codes the link phase owns.
        context.budgetDiagnostics(OfbizRetrievalPlugin.DIAG_UNRESOLVED_ENTITY_NAME,
                OfbizRetrievalPlugin.DIAGNOSTIC_SAMPLE_LIMIT);
        context.budgetDiagnostics(OfbizRetrievalPlugin.DIAG_ENTITY_NOT_MODELED,
                OfbizRetrievalPlugin.DIAGNOSTIC_SAMPLE_LIMIT);
        context.budgetDiagnostics(OfbizRetrievalPlugin.DIAG_REDUCED_PRECISION,
                OfbizRetrievalPlugin.DIAGNOSTIC_SAMPLE_LIMIT);

        List<Link> links = new ArrayList<>();
        Set<String> notModeledSeen = new LinkedHashSet<>();

        for (OfbizDelegatorScanner.ResolvedCall call
                : OfbizDelegatorScanner.scan(projectRoot, context::accepts)) {
            if (!call.isLiteral() || call.entityName() == null) {
                context.emitBudgeted(unresolved(call, generationId));
                continue;
            }
            String entityName = call.entityName();

            // Known view → suppress the edge; the XML declaration phase already budgeted the skip.
            // The Java leg does NOT re-emit view_entity_skipped (T093 cross-phase ownership).
            if (model.knownViews().contains(entityName)) {
                continue;
            }

            boolean modeled = model.entityMap().containsKey(entityName);
            DatabaseTableIdentity target =
                    OfbizTableIdentity.resolveEdgeTarget(entityName, model.entityMap());
            String targetId = ArtifactIds.databaseTable(target);

            links.add(link(call, targetId, target, generationId));
            // Every HEURISTIC edge → a budgeted reduced_precision sample.
            context.emitBudgeted(reducedPrecision(call, targetId, generationId));

            if (!modeled && notModeledSeen.add(entityName)) {
                context.emitBudgeted(entityNotModeled(call, entityName, targetId, generationId));
            }
        }

        context.flushDiagnosticBudgets();
        return List.copyOf(links);
    }

    private static Link link(OfbizDelegatorScanner.ResolvedCall call, String targetId,
            DatabaseTableIdentity target, String generationId) {
        String physical = target.table().original();
        String reason = "Delegator " + call.linkType() + " " + physical;
        Map<String, Object> fields = new LinkedHashMap<>(target.fields());
        fields.put("table", physical);
        Evidence evidence = new Evidence(OfbizRetrievalPlugin.PRODUCER, call.sourcePath(),
                call.line(), call.line(), call.fragment(), reason, Confidence.HEURISTIC,
                EvidencePrecision.PARTIAL_LINE);
        // Include the call-site line in the id so two same-(method,type,table) call sites in one method
        // stay DISTINCT edges (per-call-site graph fidelity; reachability is preserved either way).
        String id = call.enclosingMethodId() + ":" + call.linkType() + ":" + targetId
                + "@" + call.sourcePath() + ":" + call.line();
        return new Link(id, call.enclosingMethodId(), targetId, call.linkType(), Confidence.HEURISTIC,
                reason, Map.copyOf(fields), OfbizRetrievalPlugin.PRODUCER, generationId, List.of(evidence));
    }

    private static Diagnostic unresolved(OfbizDelegatorScanner.ResolvedCall call, String generationId) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("sourcePath", call.sourcePath());
        details.put("line", call.line());
        details.put("method", call.methodName());
        details.put("targetEmitted", false);
        Evidence evidence = new Evidence(OfbizRetrievalPlugin.PRODUCER, call.sourcePath(),
                call.line(), call.line(), call.fragment(),
                "Non-literal entity-name argument could not be resolved", Confidence.HEURISTIC,
                EvidencePrecision.PARTIAL_LINE);
        return new Diagnostic(OfbizRetrievalPlugin.DIAG_UNRESOLVED_ENTITY_NAME, DiagnosticSeverity.WARN,
                "OFBiz delegator call has a non-literal entity-name argument: " + call.methodName(),
                List.of(), call.sourcePath(), List.of(evidence),
                "Use a string-literal entity-name or add a manual link.",
                generationId, OfbizRetrievalPlugin.PRODUCER, details);
    }

    private static Diagnostic entityNotModeled(OfbizDelegatorScanner.ResolvedCall call,
            String entityName, String targetId, String generationId) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("entityName", entityName);
        details.put("derivedTable", OfbizTableIdentity.javaNameToDbName(entityName));
        details.put("targetTableId", targetId);
        details.put("sampleCallSite", call.sourcePath() + ":" + call.line());
        Evidence evidence = new Evidence(OfbizRetrievalPlugin.PRODUCER, call.sourcePath(),
                call.line(), call.line(), call.fragment(),
                "Entity not modeled in any entitymodel; table salvage-minted", Confidence.HEURISTIC,
                EvidencePrecision.PARTIAL_LINE);
        return new Diagnostic(OfbizRetrievalPlugin.DIAG_ENTITY_NOT_MODELED, DiagnosticSeverity.INFO,
                "OFBiz delegator references an entity absent from every entitymodel: " + entityName,
                List.of(), call.sourcePath(), List.of(evidence),
                "Add the entity to an entitymodel.xml or confirm the salvaged table mapping.",
                generationId, OfbizRetrievalPlugin.PRODUCER, details);
    }

    private static Diagnostic reducedPrecision(OfbizDelegatorScanner.ResolvedCall call,
            String targetId, String generationId) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("sourcePath", call.sourcePath());
        details.put("line", call.line());
        details.put("sourceMethodId", call.enclosingMethodId());
        details.put("targetTableId", targetId);
        details.put("linkType", call.linkType());
        Evidence evidence = new Evidence(OfbizRetrievalPlugin.PRODUCER, call.sourcePath(),
                call.line(), call.line(), call.fragment(),
                "Heuristic delegator edge (runtime-string entity name)", Confidence.HEURISTIC,
                EvidencePrecision.PARTIAL_LINE);
        return new Diagnostic(OfbizRetrievalPlugin.DIAG_REDUCED_PRECISION, DiagnosticSeverity.WARN,
                "OFBiz delegator edge minted at HEURISTIC confidence: " + call.methodName(),
                List.of(), call.sourcePath(), List.of(evidence),
                "Confirm the runtime entity-name; the edge confidence is HEURISTIC.",
                generationId, OfbizRetrievalPlugin.PRODUCER, details);
    }
}
