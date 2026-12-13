package io.effective.retrieval.plugin.entrypointxml;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import java.util.Map;
import java.util.Set;

/**
 * Feature 371 — the semantic tiers for the XML-DSL entrypoint plugin's own link types.
 *
 * <p>The three {@code entrypoint.profile.*} bridges are {@link LinkTypeTier#CROSS_STACK}: each crosses
 * out of an XML configuration DSL into Java (or into another DSL-declared service). The co-produced
 * {@code writes} terminal is {@link LinkTypeTier#DATA_ACCESS}: it reaches a database table.
 */
public class EntrypointXmlLinkTypeContribution implements LinkTypeSemanticContribution {

    @Override
    public String pluginId() {
        return EntrypointXmlRetrievalPlugin.PLUGIN_ID;
    }

    @Override
    public Map<String, LinkTypeTier> linkTypeTiers() {
        return Map.of(
                EntrypointXmlHandlerLinkExtractor.LINK_TYPE, LinkTypeTier.CROSS_STACK,
                EntrypointXmlHandlerLinkExtractor.SERVICE_LINK_TYPE, LinkTypeTier.CROSS_STACK,
                EntrypointXmlInvokesServiceLinkExtractor.LINK_TYPE, LinkTypeTier.CROSS_STACK,
                EntrypointXmlRetrievalPlugin.WRITES_LINK_TYPE, LinkTypeTier.DATA_ACCESS,
                // Feature 510: entrypoint → spring.bean, out of the XML DSL into the bean registry.
                EntrypointXmlHandlerLinkExtractor.HANDLER_BEAN_LINK_TYPE, LinkTypeTier.CROSS_STACK);
    }

    /**
     * Feature 526: a search that finds a handler also serves the XML entries it handles. The three handler links
     * point from an entry to its Java method or bean, so the appendix walks them in reverse from a handler seed.
     * {@code invokes_service} is already in the frozen scope and {@code writes} reaches a table, so neither is here.
     */
    @Override
    public Set<String> appendixFollows() {
        return Set.of(EntrypointXmlHandlerLinkExtractor.LINK_TYPE,
                EntrypointXmlHandlerLinkExtractor.SERVICE_LINK_TYPE,
                EntrypointXmlHandlerLinkExtractor.HANDLER_BEAN_LINK_TYPE);
    }

    @Override
    public Set<String> ownedArtifactKinds() {
        return Set.of(EntrypointXmlArtifactExtractor.KIND,
                EntrypointXmlArtifactExtractor.SERVICE_KIND,
                EntrypointXmlArtifactExtractor.SERVICE_ROUTE_KIND);
    }
}
