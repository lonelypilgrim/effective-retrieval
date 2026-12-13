package io.effective.retrieval.plugin.webxml;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Feature 150 — emits EXACT {@code web.routes_to} links {@code web.mapping → web.servlet|web.filter},
 * joining a mapping's {@code targetName} ({@code <servlet-name>}/{@code <filter-name>}, trimmed +
 * case-sensitive) to the declared servlet/filter of the same name in the same file (FR-006).
 *
 * <p>A mapping whose (trimmed) name matches no declared servlet/filter emits a
 * {@code web-xml.routes_to_unresolved} diagnostic and NO link (honest dangling mapping). Evidence is at
 * the mapping element line.
 */
final class WebRoutesToLinkExtractor {

    static final String LINK_TYPE = "web.routes_to";
    static final String PRODUCER = WebXmlDiagnosticCodes.PRODUCER;
    static final String GENERATION_ID = "graph-1";

    List<Link> extract(List<Artifact> artifacts, Consumer<Diagnostic> sink) {
        // Index declared servlets/filters by (sourcePath, name) so the join is file-scoped.
        Map<String, Artifact> servletsByKey = new LinkedHashMap<>();
        Map<String, Artifact> filtersByKey = new LinkedHashMap<>();
        for (Artifact a : artifacts) {
            switch (a.kind()) {
                case WebXmlArtifactExtractor.KIND_SERVLET ->
                        servletsByKey.put(key(a.sourceLocation(), a.name()), a);
                case WebXmlArtifactExtractor.KIND_FILTER ->
                        filtersByKey.put(key(a.sourceLocation(), a.name()), a);
                default -> { /* ignore */ }
            }
        }

        List<Link> links = new ArrayList<>();
        for (Artifact a : artifacts) {
            if (!WebXmlArtifactExtractor.KIND_MAPPING.equals(a.kind())) {
                continue;
            }
            String targetKind = stringField(a, "targetKind");
            String targetName = stringField(a, "targetName");
            if (targetName == null || targetName.isBlank()) {
                sink.accept(unresolved(a, targetKind, targetName));
                continue;
            }
            Map<String, Artifact> index = WebXmlArtifactExtractor.TARGET_KIND_SERVLET.equals(targetKind)
                    ? servletsByKey : filtersByKey;
            Artifact target = index.get(key(a.sourceLocation(), targetName));
            if (target == null) {
                sink.accept(unresolved(a, targetKind, targetName));
                continue;
            }
            links.add(link(a, target));
        }
        return links;
    }

    private Link link(Artifact mapping, Artifact target) {
        int line = firstLine(mapping);
        Evidence evidence = new Evidence(PRODUCER, mapping.sourceLocation(), line, line, "",
                "web.xml mapping routes to declared " + target.kind(), Confidence.EXACT,
                EvidencePrecision.EXACT_LINE);
        String id = mapping.id() + ":" + LINK_TYPE + ":" + target.id();
        return new Link(id, mapping.id(), target.id(), LINK_TYPE, Confidence.EXACT,
                "Mapping " + mapping.name() + " routes to " + target.kind() + " " + target.name(),
                Map.of(), PRODUCER, GENERATION_ID, List.of(evidence));
    }

    private Diagnostic unresolved(Artifact mapping, String targetKind, String targetName) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("mappingId", mapping.id());
        details.put("targetKind", targetKind == null ? "" : targetKind);
        details.put("targetName", targetName == null ? "" : targetName);
        return new Diagnostic(WebXmlDiagnosticCodes.ROUTES_TO_UNRESOLVED, DiagnosticSeverity.INFO,
                "web.xml mapping " + mapping.id() + " names " + targetKind + " '"
                        + (targetName == null ? "" : targetName) + "' which is not declared in the same file.",
                List.of(mapping.id()), mapping.sourceLocation(), List.of(),
                "Verify the <" + targetKind + "-name> matches a declared <" + targetKind + "> name "
                        + "(trimmed, case-sensitive).",
                GENERATION_ID, PRODUCER, details);
    }

    private static String key(String sourcePath, String name) {
        return sourcePath + "\0" + name;
    }

    private static String stringField(Artifact a, String field) {
        Object v = a.fields().get(field);
        return v instanceof String s ? s : null;
    }

    private static int firstLine(Artifact a) {
        if (a.evidence().isEmpty() || a.evidence().get(0).lineStart() == null) {
            return 1;
        }
        return a.evidence().get(0).lineStart();
    }
}
