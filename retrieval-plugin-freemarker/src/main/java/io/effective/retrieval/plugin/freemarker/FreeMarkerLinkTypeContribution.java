package io.effective.retrieval.plugin.freemarker;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import java.util.Map;
import java.util.Set;

/**
 * Feature 371 — the semantic tiers for the FreeMarker plugin's own link types.
 *
 * <p>{@code template.referenced_by} and {@code template.loads_js} are both
 * {@link LinkTypeTier#CROSS_STACK}: each crosses from the view layer into another stack (Java action
 * code, and JavaScript respectively). Both tiers are carried over unchanged from the clustering SPI
 * this contribution was promoted from.
 */
public class FreeMarkerLinkTypeContribution implements LinkTypeSemanticContribution {
    @Override public String pluginId() { return "freemarker"; }

    @Override public Map<String, LinkTypeTier> linkTypeTiers() {
        return Map.of(
                FreeMarkerReverseLinkExtractor.LINK_TEMPLATE_REFERENCED_BY, LinkTypeTier.CROSS_STACK,
                FreeMarkerJsLinkExtractor.LINK_TEMPLATE_LOADS_JS, LinkTypeTier.CROSS_STACK
        );
    }

    @Override public Set<String> ownedArtifactKinds() {
        return Set.of("ftl.template");
    }
}
