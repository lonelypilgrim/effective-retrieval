package io.effective.retrieval.plugin.markdown;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import java.util.Map;
import java.util.Set;

/**
 * Feature 371 — markdown's link-type semantics.
 *
 * <p>Both types are {@link LinkTypeTier#WEAK}: a documentation containment or reference edge,
 * deliberately weak — prose about code should never outrank a structural edge between the code.
 *
 * <p>The supersession types ({@code doc.superseded_by}/{@code doc.supersedes}) are outside the frozen
 * population this feature declares and are left undeclared rather than given an unchecked tier.
 */
public class MarkdownLinkTypeContribution implements LinkTypeSemanticContribution {

    @Override
    public String pluginId() {
        return MarkdownConfig.PLUGIN_ID;
    }

    @Override
    public Map<String, LinkTypeTier> linkTypeTiers() {
        return Map.of(
                MarkdownNames.LINK_CONTAINS, LinkTypeTier.WEAK,
                MarkdownNames.LINK_REFERENCES, LinkTypeTier.WEAK);
    }

    @Override
    public Set<String> ownedArtifactKinds() {
        return Set.of(MarkdownNames.KIND_FILE, MarkdownNames.KIND_SECTION);
    }
}
