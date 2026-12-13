package io.effective.retrieval.plugin.freemarker;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Emits {@code template.referenced_by} reverse links from
 * {@code ftl.template} artifacts back to the {@code struts.action}
 * artifacts whose {@code forwards[i].path} resolves to the template
 * (mirrors 044's forward {@code renders_template} matching strategy).
 *
 * <p>Per D11: evidence sourcePath/lineStart point at the action's
 * forward XML element line (same as the forward link's evidence);
 * producer is "freemarker" (the owning plugin of the source artifact
 * `ftl.template`, per D2).
 */
final class FreeMarkerReverseLinkExtractor {

    private static final String PRODUCER = "freemarker";
    private static final String GENERATION_ID = "graph-1";
    static final String LINK_TEMPLATE_REFERENCED_BY = "template.referenced_by";

    @SuppressWarnings("unchecked")
    List<Link> extract(List<Artifact> templates, List<Artifact> actions) {
        if (templates.isEmpty() || actions.isEmpty()) {
            return List.of();
        }
        List<Link> links = new ArrayList<>();
        for (Artifact template : templates) {
            String templateLoc = template.sourceLocation();
            if (templateLoc == null) continue;
            for (Artifact action : actions) {
                Object forwardsRaw = action.fields().get("forwards");
                if (!(forwardsRaw instanceof List<?> forwards)) continue;
                Set<String> emitted = new LinkedHashSet<>();
                for (Object fwdRaw : forwards) {
                    if (!(fwdRaw instanceof Map<?, ?> fwd)) continue;
                    Object pathObj = fwd.get("path");
                    if (pathObj == null) continue;
                    String fwdPath = String.valueOf(pathObj);
                    if (!fwdPath.toLowerCase().endsWith(".ftl")) continue;
                    String normalized = fwdPath.startsWith("/") ? fwdPath.substring(1) : fwdPath;
                    if (!templateLoc.endsWith(normalized)) continue;
                    if (!emitted.add(action.id())) continue;
                    Object lineObj = fwd.get("line");
                    int line = lineObj instanceof Integer i ? i : firstActionLine(action);
                    Evidence evidence = new Evidence(PRODUCER, action.sourceLocation(),
                            line, line, "",
                            "Template " + templateLoc + " referenced by action " + action.id(),
                            Confidence.INFERRED, EvidencePrecision.EXACT_LINE);
                    String linkId = template.id() + ":" + LINK_TEMPLATE_REFERENCED_BY + ":" + action.id();
                    links.add(new Link(linkId, template.id(), action.id(),
                            LINK_TEMPLATE_REFERENCED_BY,
                            Confidence.INFERRED,
                            "Template " + templateLoc + " referenced by " + action.id() + " forward",
                            Map.of("forwardPath", fwdPath),
                            PRODUCER, GENERATION_ID, List.of(evidence)));
                }
            }
        }
        return links;
    }

    private static int firstActionLine(Artifact action) {
        if (action.evidence() == null || action.evidence().isEmpty()) return 1;
        Integer line = action.evidence().get(0).lineStart();
        return line == null ? 1 : line;
    }
}
