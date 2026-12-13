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
 * Feature 287 (FR-004/FR-005/FR-006/FR-002/FR-003/FR-022) — {@code java.method} -&gt;
 * {@code config.property}: for each gate-passing {@code distinctiveStringLiterals} entry on a
 * {@code java.method} artifact, joins to the {@code config.property} whose {@code key} field equals the
 * literal, but ONLY when that key is UNIQUE across all {@code config.property} artifacts (FR-019 — the
 * hard anti-fabrication gate). Zero or ambiguous (&gt;=2) matches emit nothing for that token; no
 * arbitrary pick.
 *
 * <p>Reads only {@code kind()}/{@code fields()} off {@link LinkContext#artifacts()} (Principle I — no
 * plugin-to-plugin dependency; precedent: {@code JavaScriptEndpointLinkExtractor}).
 */
public final class ResolvesConfigKeyLinkExtractor implements LinkExtractor {

    private static final String PRODUCER = "lexical-join";
    private static final String JAVA_METHOD_KIND = "java.method";
    private static final String CONFIG_PROPERTY_KIND = "config.property";

    @Override
    public List<Link> extract(LinkContext context) {
        List<Artifact> artifacts = context.artifacts();
        Map<String, List<Artifact>> byKey = new LinkedHashMap<>();
        for (Artifact artifact : artifacts) {
            if (!CONFIG_PROPERTY_KIND.equals(artifact.kind())) {
                continue;
            }
            Object key = artifact.fields().get("key");
            if (key instanceof String keyString && !keyString.isEmpty()) {
                byKey.computeIfAbsent(keyString, k -> new ArrayList<>()).add(artifact);
            }
        }

        List<Link> candidates = new ArrayList<>();
        for (Artifact method : artifacts) {
            if (!JAVA_METHOD_KIND.equals(method.kind())) {
                continue;
            }
            for (LiteralEntry entry : distinctiveLiterals(method)) {
                if (!LexicalGate.isDistinctiveJoinToken(entry.value())) {
                    continue;
                }
                List<Artifact> matches = byKey.get(entry.value());
                if (matches == null || matches.size() != 1) {
                    continue; // zero or ambiguous — FR-019: no arbitrary pick, drop silently
                }
                candidates.add(buildLink(method, matches.get(0), entry));
            }
        }

        // FR-022: deterministic emission — sort by (sourceId, targetId), dedupe (sourceId,type,targetId).
        candidates.sort(Comparator.comparing(Link::sourceId).thenComparing(Link::targetId));
        List<Link> deduped = new ArrayList<>();
        java.util.Set<String> seen = new java.util.LinkedHashSet<>();
        for (Link link : candidates) {
            if (seen.add(link.sourceId() + "\u0000" + link.type() + "\u0000" + link.targetId())) {
                deduped.add(link);
            }
        }
        return deduped;
    }

    private static Link buildLink(Artifact method, Artifact property, LiteralEntry entry) {
        String linkId = method.id() + ":" + LexicalLinkTypes.RESOLVES_CONFIG_KEY + ":" + property.id();
        String reason = "Java method literal '" + entry.value() + "' matches config.property key '"
                + entry.value() + "'";
        Evidence evidence = new Evidence(PRODUCER, method.sourceLocation(), entry.line(), entry.line(),
                "", reason, Confidence.HEURISTIC, EvidencePrecision.EXACT_LINE);
        return new Link(linkId, method.id(), property.id(), LexicalLinkTypes.RESOLVES_CONFIG_KEY,
                Confidence.HEURISTIC, reason, Map.of(), PRODUCER, method.generationId(), List.of(evidence));
    }

    @SuppressWarnings("unchecked")
    private static List<LiteralEntry> distinctiveLiterals(Artifact method) {
        Object raw = method.fields().get("distinctiveStringLiterals");
        if (!(raw instanceof List<?> list)) {
            return List.of();
        }
        List<LiteralEntry> out = new ArrayList<>();
        for (Object o : list) {
            if (o instanceof Map<?, ?> m) {
                Object value = m.get("value");
                Object line = m.get("line");
                if (value instanceof String s) {
                    int lineNo = line instanceof Number n ? n.intValue() : 1;
                    out.add(new LiteralEntry(s, lineNo));
                }
            }
        }
        return out;
    }

    private record LiteralEntry(String value, int line) {
    }
}
