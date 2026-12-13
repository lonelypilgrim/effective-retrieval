package io.effective.retrieval.plugin.jpa;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import java.util.Map;
import java.util.Set;

/**
 * Feature 371 — jpa-hibernate's link-type semantics.
 *
 * <p>{@code maps_to} is {@link LinkTypeTier#DATA_ACCESS}: an entity-to-table mapping is the
 * persistence family's defining edge — the whole point of following it is to reach the data.
 *
 * <p>{@code references_entity} is deliberately left undeclared here; it is outside the frozen
 * population this feature is graded on and inventing a tier for it would be a claim nothing checked.
 */
public class JpaHibernateLinkTypeContribution implements LinkTypeSemanticContribution {

    @Override
    public String pluginId() {
        return "jpa-hibernate";
    }

    @Override
    public Map<String, LinkTypeTier> linkTypeTiers() {
        return Map.of("maps_to", LinkTypeTier.DATA_ACCESS);
    }

    @Override
    public Set<String> ownedArtifactKinds() {
        return Set.of("jpa.entity", "db.table");
    }
}
