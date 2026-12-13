package io.effective.retrieval.plugin.webxml;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import java.util.Map;
import java.util.Set;

/**
 * Feature 371 — the semantic tiers for the web.xml plugin's own link types.
 *
 * <p>Both are {@link LinkTypeTier#CROSS_STACK}: {@code web.handled_by} crosses the deployment
 * descriptor into Java, and {@code web.routes_to} carries an HTTP URL pattern onto the declared
 * servlet/filter that serves it.
 */
public class WebXmlLinkTypeContribution implements LinkTypeSemanticContribution {

    @Override
    public String pluginId() {
        return WebXmlRetrievalPlugin.PLUGIN_ID;
    }

    @Override
    public Map<String, LinkTypeTier> linkTypeTiers() {
        return Map.of(
                WebHandledByLinkExtractor.LINK_TYPE, LinkTypeTier.CROSS_STACK,
                WebRoutesToLinkExtractor.LINK_TYPE, LinkTypeTier.CROSS_STACK);
    }

    @Override
    public Set<String> ownedArtifactKinds() {
        return Set.of(WebXmlArtifactExtractor.KIND_SERVLET, WebXmlArtifactExtractor.KIND_FILTER,
                WebXmlArtifactExtractor.KIND_LISTENER, WebXmlArtifactExtractor.KIND_MAPPING);
    }

    /**
     * Feature 527: a search that seeds a servlet or filter declaration serves its URL mappings; the appendix walks
     * {@code web.routes_to} in reverse, from the declaration to each mapping. {@code web.handled_by} is already in the
     * frozen appendix scope, so declaring it would be refused as a baseline collision.
     */
    @Override
    public Set<String> appendixFollows() {
        return Set.of(WebRoutesToLinkExtractor.LINK_TYPE);
    }
}
