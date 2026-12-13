package io.effective.retrieval.plugin.javadoc;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import java.util.Map;
import java.util.Set;

/**
 * Feature 371 — javadoc's link-type semantics.
 *
 * <p>Both types are {@link LinkTypeTier#WEAK}: a documentation reference, deliberately weak — it
 * should never outrank a structural edge, and generated docs can be stale in a way code cannot.
 */
public class JavadocLinkTypeContribution implements LinkTypeSemanticContribution {

    @Override
    public String pluginId() {
        return JavadocRetrievalPlugin.PLUGIN_ID;
    }

    @Override
    public Map<String, LinkTypeTier> linkTypeTiers() {
        return Map.of(
                JavadocLinkResolver.LINK_DOCUMENTS, LinkTypeTier.WEAK,
                JavadocLinkResolver.LINK_REFERENCES, LinkTypeTier.WEAK);
    }

    @Override
    public Set<String> ownedArtifactKinds() {
        return Set.of(JavadocArtifactFactory.KIND_CLASS, JavadocArtifactFactory.KIND_METHOD);
    }
}
