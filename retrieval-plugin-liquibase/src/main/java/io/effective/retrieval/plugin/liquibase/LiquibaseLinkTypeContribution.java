package io.effective.retrieval.plugin.liquibase;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import java.util.Map;
import java.util.Set;

/**
 * Feature 371 — the semantic tier for the Liquibase plugin's own link type.
 *
 * <p>{@code changeset.creates_table} is {@link LinkTypeTier#DATA_ACCESS}: it relates a changeSet to the
 * database table it materializes.
 */
public class LiquibaseLinkTypeContribution implements LinkTypeSemanticContribution {

    @Override
    public String pluginId() {
        return "liquibase";
    }

    @Override
    public Map<String, LinkTypeTier> linkTypeTiers() {
        return Map.of(LiquibaseChangesetArtifactFactory.LINK_CREATES_TABLE, LinkTypeTier.DATA_ACCESS);
    }

    @Override
    public Set<String> ownedArtifactKinds() {
        return Set.of("db.table", LiquibaseChangesetArtifactFactory.KIND);
    }
}
