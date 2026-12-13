package io.effective.retrieval.plugin.entrypointxml;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Feature 262 (D-1a-ii, FR-003/FR-005, C11a) — the cross-DSL JOIN: mints one plugin-OWNED, namespaced
 * {@code entrypoint.profile.service_route.invokes_service} link per {@code entrypoint.profile.service_route}
 * artifact, from the route to the {@code entrypoint.profile.service} entrypoint whose {@code name} field
 * equals the route's persisted {@code serviceName} (the {@code <event invoke="X">} value). Mirrors web-xml's
 * {@code WebRoutesToLinkExtractor} (a link extractor over the full artifact set), but indexes the target by
 * the {@code name} FIELD cross-file (name-only — the service id embeds the file path, so the join cannot
 * match on id).
 *
 * <p>NON-DANGLING (FR-003): a route whose {@code serviceName} matches no indexed service entrypoint mints NO
 * link (the route surfaces {@code entrypoint.unresolved_handler} at trace time instead). NOT a {@code calls}
 * edge (C11a/FR-010). 1:1 by construction (FR-005): exactly one link per route. CROSS-FILE AMBIGUITY
 * (FR-003b): when a name matches &gt;1 service entrypoint (declared in different files), the join goes to the
 * deterministic primary (LOWEST service id) AND a {@code entrypoint.profile.ambiguous_service} WARN names the
 * routed name + every matched service entrypoint (corpus-verified 0, but the honest guard is enforced).
 */
public final class EntrypointXmlInvokesServiceLinkExtractor {

    static final String LINK_TYPE = "entrypoint.profile.service_route.invokes_service";
    static final String AMBIGUOUS_SERVICE_CODE = "entrypoint.profile.ambiguous_service";
    static final String PRODUCER = "entrypoint-xml";
    private static final String GENERATION_ID = "graph-1";

    public List<Link> extract(List<Artifact> artifacts, Consumer<Diagnostic> sink) {
        // Index service entrypoints by their `name` field (cross-file, name-only). A name may map to >1
        // service (cross-file ambiguity), so collect the full candidate list per name.
        Map<String, List<Artifact>> servicesByName = new LinkedHashMap<>();
        for (Artifact artifact : artifacts) {
            if (EntrypointXmlArtifactExtractor.SERVICE_KIND.equals(artifact.kind())) {
                servicesByName.computeIfAbsent(artifact.name(), ignored -> new ArrayList<>()).add(artifact);
            }
        }
        List<Link> links = new ArrayList<>();
        for (Artifact route : artifacts) {
            if (!EntrypointXmlArtifactExtractor.SERVICE_ROUTE_KIND.equals(route.kind())) {
                continue;
            }
            Object serviceName = route.fields().get("serviceName");
            if (!(serviceName instanceof String name) || name.isBlank()) {
                continue; // no join name on the route → no link.
            }
            List<Artifact> matches = servicesByName.getOrDefault(name, List.of());
            if (matches.isEmpty()) {
                continue; // dangling: no indexed service with this name → no link (non-dangling guard).
            }
            // Deterministic primary = the lowest service id (FR-003b / FR-005: exactly one join link).
            List<Artifact> ordered = new ArrayList<>(matches);
            ordered.sort(Comparator.comparing(Artifact::id));
            Artifact primary = ordered.get(0);
            links.add(link(route, primary, name));
            if (ordered.size() > 1) {
                sink.accept(ambiguousServiceDiagnostic(route, name, ordered));
            }
        }
        return links;
    }

    private Link link(Artifact route, Artifact service, String serviceName) {
        Evidence source = route.evidence().isEmpty() ? null : route.evidence().get(0);
        String sourcePath = source != null && source.sourcePath() != null && !source.sourcePath().isBlank()
                ? source.sourcePath() : route.sourceLocation();
        Integer lineStart = source != null ? source.lineStart() : null;
        Integer lineEnd = source != null ? source.lineEnd() : null;
        String reason = "XML-config route invokes service '" + serviceName + "' resolved to service "
                + "entrypoint " + service.id();
        // FR-011: full evidence; INFERRED; reason names the routed service + the resolved entrypoint.
        Evidence evidence = new Evidence(PRODUCER, sourcePath, lineStart, lineEnd, "", reason,
                Confidence.INFERRED, EvidencePrecision.EXACT_RANGE);
        String id = route.id() + ":" + LINK_TYPE + ":" + service.id();
        return new Link(id, route.id(), service.id(), LINK_TYPE, Confidence.INFERRED, reason, Map.of(),
                PRODUCER, GENERATION_ID, List.of(evidence));
    }

    private Diagnostic ambiguousServiceDiagnostic(Artifact route, String serviceName,
            List<Artifact> orderedMatches) {
        List<String> ids = orderedMatches.stream().map(Artifact::id).toList();
        String primary = ids.get(0);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("routeId", route.id());
        details.put("serviceName", serviceName);
        details.put("primary", primary);
        details.put("candidates", ids);
        return new Diagnostic(AMBIGUOUS_SERVICE_CODE, DiagnosticSeverity.WARN,
                "Route " + route.id() + " invokes service '" + serviceName + "' which matches "
                        + ids.size() + " service entrypoints across files: " + String.join(", ", ids)
                        + ". The join goes to the deterministic primary '" + primary
                        + "' (lowest id); the alternatives are listed here.",
                ids, route.sourceLocation(), List.of(),
                "Disambiguate the service definitions (rename one) or scope the route rule to the intended "
                        + "service file; the lowest-id service was joined.",
                GENERATION_ID, PRODUCER, details);
    }
}
