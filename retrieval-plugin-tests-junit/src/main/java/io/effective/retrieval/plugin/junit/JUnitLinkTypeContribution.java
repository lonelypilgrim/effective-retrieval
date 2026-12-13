package io.effective.retrieval.plugin.junit;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import java.util.Map;
import java.util.Set;

/**
 * Feature 371 — tests-junit's link-type semantics.
 *
 * <p>Both types are {@link LinkTypeTier#TEST}: a test-to-production edge is a real, useful relation
 * but a weaker one than the structure it exercises, so it must not outrank the production edges of
 * the code under test.
 *
 * <p>{@code tests} has a second owner (ofbiz-testdef); an identical tier from both owners is
 * agreement, not a conflict.
 */
public class JUnitLinkTypeContribution implements LinkTypeSemanticContribution {

    @Override
    public String pluginId() {
        return "tests-junit";
    }

    @Override
    public Map<String, LinkTypeTier> linkTypeTiers() {
        return Map.of(
                JUnitTestsLinkExtractor.LINK_TYPE, LinkTypeTier.TEST,
                JUnitSiblingLinkExtractor.LINK_TYPE, LinkTypeTier.TEST);
    }

    @Override
    public Set<String> ownedArtifactKinds() {
        return Set.of("test.junit.method");
    }
}
