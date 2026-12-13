package io.effective.retrieval.plugin.springdata;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import java.util.Map;
import java.util.Set;

/**
 * Feature 371 — spring-data-jpa's link-type semantics.
 *
 * <p>Both types are {@link LinkTypeTier#DATA_ACCESS}: a repository binding to, or querying, an entity
 * is a persistence-family edge, and following it is how a reader reaches the data behind a repository.
 */
public class SpringDataJpaLinkTypeContribution implements LinkTypeSemanticContribution {

    @Override
    public String pluginId() {
        return SpringDataJpaRetrievalPlugin.PLUGIN_ID;
    }

    @Override
    public Map<String, LinkTypeTier> linkTypeTiers() {
        return Map.of(
                SpringDataLinkExtractor.QUERIES_ENTITY, LinkTypeTier.DATA_ACCESS,
                SpringDataLinkExtractor.REPOSITORY_FOR_ENTITY, LinkTypeTier.DATA_ACCESS);
    }

    @Override
    public Set<String> ownedArtifactKinds() {
        return Set.of("springdata.repository");
    }
}
