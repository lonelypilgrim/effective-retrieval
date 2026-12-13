package io.effective.retrieval.plugin.properties;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.model.MigrationRiskFields;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import java.util.Map;
import java.util.Set;

/**
 * Feature 371 — properties' link-type semantics.
 *
 * <p>{@code configures} is {@link LinkTypeTier#CONFIG}: a property configuring a bean or class is a
 * genuine but externally-bound relation, weaker than the code's own structure — and the plan is
 * explicit that it keeps the honest tier rather than being promoted to satisfy a reachability rule.
 *
 * <p>{@code has_risk} is {@link LinkTypeTier#WEAK}: an advisory migration-risk annotation on an
 * artifact, which should never outrank a structural edge. It has four owners (java-source,
 * properties, spring-security, struts-xml); an identical tier from each is agreement, not a conflict.
 *
 * <p>{@code reads}/{@code writes} are co-owned with mybatis/ofbiz-entity/entrypoint-xml and are
 * already declared at HEAD; this contribution does not restate them.
 */
public class PropertiesLinkTypeContribution implements LinkTypeSemanticContribution {

    @Override
    public String pluginId() {
        return "properties";
    }

    @Override
    public Map<String, LinkTypeTier> linkTypeTiers() {
        return Map.of(
                PropertyConfiguresLinkExtractor.LINK_TYPE, LinkTypeTier.CONFIG,
                MigrationRiskFields.HAS_RISK, LinkTypeTier.WEAK);
    }

    @Override
    public Set<String> ownedArtifactKinds() {
        return Set.of("config.property", MigrationRiskFields.KIND, "db.table");
    }
}
