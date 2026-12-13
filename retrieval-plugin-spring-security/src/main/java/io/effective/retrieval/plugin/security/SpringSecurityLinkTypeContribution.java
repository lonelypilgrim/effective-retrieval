package io.effective.retrieval.plugin.security;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import java.util.Map;
import java.util.Set;

/**
 * Feature 371 — the semantic tiers for the Spring Security plugin's own link types.
 *
 * <p>{@code security.protects} is {@link LinkTypeTier#CONFIG}: an externally-bound rule guarding a
 * URL pattern, a genuine relation but weaker than the code's own structure. Carried over unchanged
 * from the clustering SPI this contribution was promoted from.
 */
public class SpringSecurityLinkTypeContribution implements LinkTypeSemanticContribution {
    @Override public String pluginId() { return "spring-security"; }

    @Override public Map<String, LinkTypeTier> linkTypeTiers() {
        return Map.of(SpringProtectsLinkExtractor.LINK_TYPE, LinkTypeTier.CONFIG);
    }

    @Override public Set<String> ownedArtifactKinds() {
        return Set.of("security.rule");
    }
}
