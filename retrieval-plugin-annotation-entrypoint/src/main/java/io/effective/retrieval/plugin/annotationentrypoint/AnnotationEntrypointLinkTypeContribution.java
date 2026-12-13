package io.effective.retrieval.plugin.annotationentrypoint;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import java.util.Map;
import java.util.Set;

/**
 * Feature 371 — the semantic tier for the annotation-entrypoint plugin's own link type.
 *
 * <p>{@code entrypoint.annotated.handled_by} is {@link LinkTypeTier#CROSS_STACK}: it crosses an
 * external invocation boundary (HTTP, messaging, or whatever the configured annotation marks) into the
 * Java method that serves it.
 */
public class AnnotationEntrypointLinkTypeContribution implements LinkTypeSemanticContribution {

    @Override
    public String pluginId() {
        return AnnotationEntrypointRetrievalPlugin.PLUGIN_ID;
    }

    @Override
    public Map<String, LinkTypeTier> linkTypeTiers() {
        return Map.of(AnnotationEntrypointMethodLinkExtractor.LINK_TYPE, LinkTypeTier.CROSS_STACK);
    }

    @Override
    public Set<String> ownedArtifactKinds() {
        return Set.of(AnnotationEntrypointArtifactExtractor.KIND);
    }
}
