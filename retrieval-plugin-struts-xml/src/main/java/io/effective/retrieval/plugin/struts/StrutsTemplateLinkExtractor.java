package io.effective.retrieval.plugin.struts;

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

final class StrutsTemplateLinkExtractor {

    private static final String PRODUCER = "struts-xml";
    private static final String GENERATION_ID = "graph-1";

    @SuppressWarnings("unchecked")
    List<Link> extract(List<Artifact> actions, List<Artifact> templates) {
        if (templates.isEmpty()) {
            return List.of();
        }
        List<Link> links = new ArrayList<>();
        for (Artifact action : actions) {
            Object forwardsRaw = action.fields().get("forwards");
            if (!(forwardsRaw instanceof List<?> forwards)) continue;
            Set<String> emittedTargets = new LinkedHashSet<>();
            for (Object fwdRaw : forwards) {
                if (!(fwdRaw instanceof Map<?, ?> fwd)) continue;
                Object pathObj = fwd.get("path");
                if (pathObj == null) continue;
                String fwdPath = String.valueOf(pathObj);
                if (!fwdPath.toLowerCase().endsWith(".ftl")) continue;
                String normalized = fwdPath.startsWith("/") ? fwdPath.substring(1) : fwdPath;
                for (Artifact template : templates) {
                    String loc = template.sourceLocation();
                    if (loc == null) continue;
                    if (loc.endsWith(normalized) && emittedTargets.add(template.id())) {
                        Object lineObj = fwd.get("line");
                        int line = lineObj instanceof Integer i ? i : firstActionLine(action);
                        Evidence evidence = new Evidence(PRODUCER, action.sourceLocation(),
                                line, line, "", "Struts <forward> references template",
                                Confidence.INFERRED, EvidencePrecision.EXACT_LINE);
                        String linkId = action.id() + ":renders_template:" + template.id();
                        links.add(new Link(linkId, action.id(), template.id(),
                                StrutsXmlRetrievalPlugin.LINK_RENDERS_TEMPLATE,
                                Confidence.INFERRED,
                                "Action forward to " + fwdPath + " renders " + template.id(),
                                Map.of("forwardPath", fwdPath),
                                PRODUCER, GENERATION_ID, List.of(evidence)));
                    }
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
