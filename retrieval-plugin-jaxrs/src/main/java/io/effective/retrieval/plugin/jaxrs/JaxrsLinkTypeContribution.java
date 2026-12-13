package io.effective.retrieval.plugin.jaxrs;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import java.util.Map;
import java.util.Set;

/**
 * Feature 371 — the semantic tiers for the JAX-RS plugin's own link types.
 *
 * <p>{@code jaxrs.endpoint.handled_by} is {@link LinkTypeTier#CROSS_STACK}: an HTTP boundary crossing
 * into Java. {@code jaxrs.endpoint.mounted_under} is {@link LinkTypeTier#STRUCTURAL_MEDIUM}: it nests an
 * endpoint inside its deployment root, staying entirely within one stack.
 */
public class JaxrsLinkTypeContribution implements LinkTypeSemanticContribution {

    @Override
    public String pluginId() {
        return JaxrsRetrievalPlugin.PLUGIN_ID;
    }

    @Override
    public Map<String, LinkTypeTier> linkTypeTiers() {
        return Map.of(
                JaxrsHandlerLinkExtractor.LINK_TYPE, LinkTypeTier.CROSS_STACK,
                JaxrsMountedUnderLinkExtractor.LINK_TYPE, LinkTypeTier.STRUCTURAL_MEDIUM);
    }

    @Override
    public Set<String> ownedArtifactKinds() {
        return Set.of(JaxrsEndpointArtifactExtractor.KIND, JaxrsApplicationArtifactExtractor.KIND);
    }

    /**
     * Feature 527: a search that seeds a resource method serves the endpoint it handles; the appendix walks the handler
     * link in reverse, from the method to the endpoint. {@code mounted_under} nests an endpoint under its application
     * root and is not a handler link, so it is not declared.
     */
    @Override
    public Set<String> appendixFollows() {
        return Set.of(JaxrsHandlerLinkExtractor.LINK_TYPE);
    }
}
