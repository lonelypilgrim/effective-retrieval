package io.effective.retrieval.plugin.spring;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

public class SpringXmlInjectionLinkExtractor implements LinkExtractor {
    private static final String PRODUCER = SpringExtractionDiagnosticCodes.XML_PRODUCER;

    @Override
    public List<Link> extract(LinkContext context) {
        ProjectProfile profile = context.projectProfile();
        SpringXmlExtractionResult result = new SpringXmlBeanArtifactExtractor()
                .extractWithDiagnostics(profile.projectRoot(), profile);
        Set<String> knownIds = context.artifacts().stream()
                .map(Artifact::id)
                .collect(Collectors.toSet());
        List<Link> links = new ArrayList<>(result.injectionLinks());
        for (Link link : result.injectionLinks()) {
            if (!knownIds.contains(link.targetId())) {
                context.emit(unresolvedRefDiagnostic(link, profile));
            }
        }
        links.sort(Comparator.comparing(Link::id));
        return links;
    }

    private Diagnostic unresolvedRefDiagnostic(Link link, ProjectProfile profile) {
        String sourcePath = link.evidence().isEmpty() ? "" : link.evidence().get(0).sourcePath();
        Integer lineStart = link.evidence().isEmpty() ? null : link.evidence().get(0).lineStart();
        // lineStart is copied from the injection link's own single-line XML element evidence, which fully
        // bounds the unresolved-ref fact (feature 338).
        Evidence evidence = new Evidence(PRODUCER, sourcePath, lineStart, lineStart,
                link.targetId(), "Unresolved Spring XML injection target", Confidence.HEURISTIC,
                EvidencePrecision.EXACT_LINE);
        return new Diagnostic(SpringExtractionDiagnosticCodes.XML_UNRESOLVED_REF,
                DiagnosticSeverity.WARN,
                "Spring XML injection references bean '" + link.targetId() + "' which is not in the artifact index.",
                List.of(link.sourceId()), sourcePath, List.of(evidence),
                "Define the referenced bean or remove the injection.",
                profile.profileHash(), PRODUCER,
                Map.of("sourceId", link.sourceId(), "targetId", link.targetId(),
                        "injectionKind", link.fields().getOrDefault("injectionKind", "")));
    }
}
