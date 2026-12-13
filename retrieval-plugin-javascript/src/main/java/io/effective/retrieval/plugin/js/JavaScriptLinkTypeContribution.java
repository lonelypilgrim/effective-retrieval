package io.effective.retrieval.plugin.js;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import java.util.Map;
import java.util.Set;

/**
 * Feature 371 — the semantic tiers for the JavaScript plugin's own link types.
 *
 * <p>{@code js.calls_endpoint} is {@link LinkTypeTier#CROSS_STACK}: a browser-side call crossing the
 * HTTP boundary into server code. {@code js.imports} is {@link LinkTypeTier#STRUCTURAL_MEDIUM}: a
 * module dependency staying entirely within the JavaScript stack.
 */
public class JavaScriptLinkTypeContribution implements LinkTypeSemanticContribution {
    @Override public String pluginId() { return "javascript"; }

    @Override public Map<String, LinkTypeTier> linkTypeTiers() {
        return Map.of(
                JavaScriptRetrievalPlugin.LINK_CALLS_ENDPOINT, LinkTypeTier.CROSS_STACK,
                JavaScriptRetrievalPlugin.LINK_IMPORTS, LinkTypeTier.STRUCTURAL_MEDIUM);
    }

    @Override public Set<String> ownedArtifactKinds() {
        return Set.of("js.file");
    }
}
