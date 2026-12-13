package io.effective.retrieval.plugin.struts;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import java.util.Map;
import java.util.Set;

/**
 * Feature 371 — the semantic tiers for the Struts XML plugin's own link types.
 *
 * <p>{@code renders_template} is {@link LinkTypeTier#CROSS_STACK}: an action handing off to the view
 * layer.
 *
 * <p>{@code bean.backs_action} is {@link LinkTypeTier#STRUCTURAL_MEDIUM} (feature 060 C3, renamed
 * from {@code uses_bean} with the tier unchanged) — the action-to-bean coupling is structurally
 * meaningful but stays within a single stack layer. Both tiers are carried over unchanged from the
 * clustering SPI this contribution was promoted from.
 */
public class StrutsLinkTypeContribution implements LinkTypeSemanticContribution {
    @Override public String pluginId() { return "struts-xml"; }

    @Override public Map<String, LinkTypeTier> linkTypeTiers() {
        return Map.of(
                StrutsXmlRetrievalPlugin.LINK_RENDERS_TEMPLATE, LinkTypeTier.CROSS_STACK,
                BeanBacksActionLinkExtractor.LINK_TYPE, LinkTypeTier.STRUCTURAL_MEDIUM
        );
    }

    @Override public Set<String> ownedArtifactKinds() {
        return Set.of("struts.action");
    }
}
