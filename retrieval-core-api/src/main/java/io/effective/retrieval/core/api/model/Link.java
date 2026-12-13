package io.effective.retrieval.core.api.model;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public record Link(
        String id,
        String sourceId,
        String targetId,
        String type,
        Confidence confidence,
        String reason,
        Map<String, Object> fields,
        String producer,
        String generationId,
        List<Evidence> evidence
) {
    public Link {
        id = required(id, "id");
        sourceId = required(sourceId, "sourceId");
        targetId = required(targetId, "targetId");
        type = requireLinkType(type);
        confidence = Objects.requireNonNull(confidence, "confidence");
        reason = required(reason, "reason");
        producer = required(producer, "producer");
        generationId = required(generationId, "generationId");
        fields = Map.copyOf(fields == null ? Map.of() : fields);
        evidence = List.copyOf(Objects.requireNonNull(evidence, "evidence"));
        if (evidence.isEmpty()) {
            throw new IllegalArgumentException("link evidence is required");
        }
    }

    public static Link merge(List<Link> links) {
        if (links == null || links.isEmpty()) {
            throw new IllegalArgumentException("links are required");
        }
        Link best = links.stream()
                .max(Comparator.comparingInt(link -> precedence(link.confidence())))
                .orElseThrow();
        List<Evidence> mergedEvidence = links.stream().flatMap(link -> link.evidence().stream()).toList();
        return new Link(best.id(), best.sourceId(), best.targetId(), best.type(), best.confidence(), best.reason(),
                best.fields(), best.producer(), best.generationId(), mergedEvidence);
    }

    private static int precedence(Confidence confidence) {
        return switch (confidence) {
            case MANUAL -> 4;
            case EXACT -> 3;
            case INFERRED -> 2;
            case HEURISTIC -> 1;
        };
    }

    private static String required(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + " is required");
        }
        return value.trim();
    }

    private static String requireLinkType(String value) {
        String type = required(value, "link type");
        if (!isLinkType(type)) {
            throw new IllegalArgumentException("link type must be a namespaced lower-case value without hyphens: " + value);
        }
        return type;
    }

    /**
     * Feature 455: the language {@code [a-z][a-z0-9_]*(\.[a-z][a-z0-9_]*)*}, whole string, without a regex.
     * {@code Pattern.matcher(...)} allocated a {@code Matcher} (about 384 bytes) on every {@code Link}, and
     * {@code InMemoryGraphSnapshot} builds a {@code Link} for every edge a caller reads: about 85% of a
     * materialized link's bytes. One or more {@code .}-separated segments, each a lower-case ASCII letter
     * followed by lower-case ASCII letters, digits or {@code _}.
     */
    private static boolean isLinkType(String type) {
        boolean segmentStart = true;
        for (int i = 0; i < type.length(); i++) {
            char c = type.charAt(i);
            if (segmentStart) {
                if (c < 'a' || c > 'z') {
                    return false;
                }
                segmentStart = false;
            } else if (c == '.') {
                segmentStart = true;
            } else if ((c < 'a' || c > 'z') && (c < '0' || c > '9') && c != '_') {
                return false;
            }
        }
        return !segmentStart;
    }
}
