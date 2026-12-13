package io.effective.retrieval.plugin.security;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.structure.StructureSection;
import io.effective.retrieval.core.api.model.structure.StructureSectionItem;
import io.effective.retrieval.core.api.plugin.StructureContext;
import io.effective.retrieval.core.api.plugin.StructureProvider;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Rich {@link StructureProvider} for {@code security.rule} artifacts (Feature 063):
 * surfaces the rule's URL pattern, full access expression, HTTP method, and channel
 * requirement from the fields the Spring Security extractor (043) already populated.
 * Pure function of {@link Artifact#fields()} — no graph, no I/O.
 */
public final class SpringSecurityStructureProvider implements StructureProvider {

    @Override
    public String pluginId() {
        return "spring-security";
    }

    @Override
    public Set<String> supportedKinds() {
        return Set.of("security.rule");
    }

    @Override
    public List<StructureSection> sections(Artifact artifact, StructureContext ctx) {
        // ctx not consulted: a security rule yields at most four fixed scalar facts,
        // always within any reasonable maxItemsPerSection (matches StrutsStructureProvider's
        // facts-section precedent).
        Map<String, Object> fields = artifact.fields();
        List<StructureSectionItem> items = new ArrayList<>();
        addFact(items, "pattern", fields.get("pattern"));
        addFact(items, "access", fields.get("access"));
        addFact(items, "method", fields.get("method"));
        addFact(items, "requiresChannel", fields.get("requiresChannel"));
        // Feature 082R(c): readable profile label so an agent can answer "which/both profiles?".
        addFact(items, "profileLabel", fields.get("profileLabel"));
        // Feature 077: profile discriminator — which security XML + <http> block this rule came from.
        addFact(items, "sourceFile", fields.get("sourceFile"));
        addFact(items, "httpBlockIndex", fields.get("httpBlockIndex"));
        return items.isEmpty() ? List.of() : List.of(StructureSection.of("rule", "Security Rule", items));
    }

    private static void addFact(List<StructureSectionItem> items, String label, Object value) {
        String text = value == null ? null : String.valueOf(value);
        if (text != null && !text.isBlank()) {
            items.add(StructureSectionItem.of(label, "fact", text));
        }
    }
}
