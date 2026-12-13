package io.effective.retrieval.plugin.properties;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Feature 067 — emits a {@code configures} link from a {@code config.property} to an EXISTING
 * consumer whose name matches the property key's leading segment, resolved against the configured
 * target kinds IN PREFERENCE ORDER (default {@code [spring.bean, java.class]}). The first kind that
 * yields EXACTLY ONE match wins, so a {@code dataSource} property links to the {@code dataSource}
 * BEAN even when a {@code DataSource} class also exists. NEVER links to a non-existent target.
 */
public class PropertyConfiguresLinkExtractor implements LinkExtractor {

    static final String LINK_TYPE = "configures";
    private static final String PRODUCER = "properties";
    private static final List<String> DEFAULT_TARGET_KINDS = List.of("spring.bean", "java.class");

    @Override
    public List<Link> extract(LinkContext context) {
        List<Artifact> artifacts = context.artifacts();
        List<String> targetKinds = targetKinds(context.projectProfile());
        // One lower-cased name -> ids index per target kind, preserving preference order.
        Map<String, Map<String, List<String>>> indexByKind = new LinkedHashMap<>();
        for (String kind : targetKinds) {
            indexByKind.put(kind, new LinkedHashMap<>());
        }
        for (Artifact artifact : artifacts) {
            Map<String, List<String>> index = indexByKind.get(artifact.kind());
            if (index == null || artifact.name() == null) {
                continue;
            }
            String nameKey = artifact.name().toLowerCase(Locale.ROOT);
            if (!nameKey.isEmpty()) {
                index.computeIfAbsent(nameKey, key -> new ArrayList<>()).add(artifact.id());
            }
        }
        List<Link> links = new ArrayList<>();
        for (Artifact property : artifacts) {
            if (!"config.property".equals(property.kind())) {
                continue;
            }
            String segment = leadingSegment(property.name());
            if (segment.isEmpty()) {
                continue;
            }
            String targetId = resolve(segment, targetKinds, indexByKind);
            if (targetId == null) {
                continue;
            }
            List<Evidence> evidence = property.evidence().isEmpty()
                    ? List.of() : List.of(property.evidence().get(0));
            links.add(new Link(property.id() + ":" + LINK_TYPE + ":" + targetId,
                    property.id(), targetId, LINK_TYPE, Confidence.INFERRED,
                    "Property key segment matches consumer name", Map.of(),
                    PRODUCER, property.generationId(), evidence));
        }
        return links;
    }

    private static String resolve(String segment, List<String> targetKinds,
            Map<String, Map<String, List<String>>> indexByKind) {
        for (String kind : targetKinds) {
            List<String> matches = indexByKind.get(kind).get(segment);
            if (matches != null && matches.size() == 1) {
                return matches.get(0);
            }
        }
        return null;
    }

    private static String leadingSegment(String key) {
        if (key == null) {
            return "";
        }
        String lower = key.toLowerCase(Locale.ROOT);
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if (c == '.' || c == '-' || c == '_') {
                return lower.substring(0, i);
            }
        }
        return lower;
    }

    @SuppressWarnings("unchecked")
    private static List<String> targetKinds(ProjectProfile profile) {
        if (profile == null || profile.pluginSettings() == null) {
            return DEFAULT_TARGET_KINDS;
        }
        Object properties = profile.pluginSettings().get("properties");
        if (!(properties instanceof Map<?, ?> propertiesMap)) {
            return DEFAULT_TARGET_KINDS;
        }
        Object raw = propertiesMap.get("targetKinds");
        if (!(raw instanceof List<?> list) || list.isEmpty()) {
            return DEFAULT_TARGET_KINDS;
        }
        List<String> kinds = new ArrayList<>();
        for (Object element : list) {
            if (element instanceof String text && !text.isBlank()) {
                kinds.add(text);
            }
        }
        return kinds.isEmpty() ? DEFAULT_TARGET_KINDS : List.copyOf(kinds);
    }
}
