package io.effective.retrieval.plugin.lexicaljoin;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 287 (FR-007/FR-008/FR-009/FR-002/FR-003/FR-022) — {@code config.property} -&gt;
 * {@code java.class}: for each {@code config.property}'s (already redaction-scrubbed, feature 282/G1)
 * {@code value} field that passes the FQN gate, joins to the {@code java.class} whose
 * {@link Artifact#qualifiedName()} equals the value, but ONLY when that FQN is UNIQUE across all
 * {@code java.class} artifacts (FR-019). Zero or ambiguous matches emit nothing.
 *
 * <p>Reads only {@code kind()}/{@code fields()}/{@code qualifiedName()} off {@link LinkContext#artifacts()}
 * (Principle I — no plugin-to-plugin dependency).
 */
public final class BindsClassLinkExtractor implements LinkExtractor {

    private static final String PRODUCER = "lexical-join";
    private static final String CONFIG_PROPERTY_KIND = "config.property";
    private static final String JAVA_CLASS_KIND = "java.class";

    @Override
    public List<Link> extract(LinkContext context) {
        List<Artifact> artifacts = context.artifacts();
        Map<String, List<Artifact>> byFqn = new LinkedHashMap<>();
        for (Artifact artifact : artifacts) {
            if (!JAVA_CLASS_KIND.equals(artifact.kind())) {
                continue;
            }
            String fqn = artifact.qualifiedName();
            if (fqn != null && !fqn.isEmpty()) {
                byFqn.computeIfAbsent(fqn, k -> new ArrayList<>()).add(artifact);
            }
        }

        List<Link> candidates = new ArrayList<>();
        for (Artifact property : artifacts) {
            if (!CONFIG_PROPERTY_KIND.equals(property.kind())) {
                continue;
            }
            Object rawValue = property.fields().get("value");
            if (!(rawValue instanceof String value) || !LexicalGate.isFqn(value)) {
                continue;
            }
            List<Artifact> matches = byFqn.get(value);
            if (matches == null || matches.size() != 1) {
                continue; // zero or ambiguous — FR-019: no arbitrary pick, drop silently
            }
            candidates.add(buildLink(property, matches.get(0), value));
        }

        // FR-022: deterministic emission — sort by (sourceId, targetId), dedupe (sourceId,type,targetId).
        candidates.sort(Comparator.comparing(Link::sourceId).thenComparing(Link::targetId));
        List<Link> deduped = new ArrayList<>();
        java.util.Set<String> seen = new java.util.LinkedHashSet<>();
        for (Link link : candidates) {
            if (seen.add(link.sourceId() + " " + link.type() + " " + link.targetId())) {
                deduped.add(link);
            }
        }
        return deduped;
    }

    private static Link buildLink(Artifact property, Artifact javaClass, String fqn) {
        String linkId = property.id() + ":" + LexicalLinkTypes.BINDS_CLASS + ":" + javaClass.id();
        String reason = "config.property value '" + fqn + "' matches java.class fully-qualified name";
        List<Evidence> evidence = property.evidence().isEmpty()
                ? List.of(new Evidence(PRODUCER, property.sourceLocation(), null, null, "", reason,
                        Confidence.HEURISTIC, EvidencePrecision.FILE_LEVEL))
                : List.of(new Evidence(PRODUCER, property.sourceLocation(),
                        property.evidence().get(0).lineStart(), property.evidence().get(0).lineEnd(),
                        "", reason, Confidence.HEURISTIC, EvidencePrecision.EXACT_RANGE));
        return new Link(linkId, property.id(), javaClass.id(), LexicalLinkTypes.BINDS_CLASS,
                Confidence.HEURISTIC, reason, Map.of(), PRODUCER, property.generationId(), evidence);
    }
}
