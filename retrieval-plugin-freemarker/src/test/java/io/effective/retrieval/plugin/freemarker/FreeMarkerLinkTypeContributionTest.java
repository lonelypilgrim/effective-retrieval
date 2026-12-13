package io.effective.retrieval.plugin.freemarker;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import org.junit.jupiter.api.Test;
import java.util.ServiceLoader;

import static org.junit.jupiter.api.Assertions.*;

class FreeMarkerLinkTypeContributionTest {

    private LinkTypeSemanticContribution loadContribution() {
        return ServiceLoader.load(LinkTypeSemanticContribution.class).stream()
                .map(ServiceLoader.Provider::get)
                .filter(c -> c.pluginId().equals("freemarker"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No LinkTypeSemanticContribution for freemarker found via ServiceLoader"));
    }

    @Test
    void pluginId() {
        assertEquals("freemarker", loadContribution().pluginId());
    }

    @Test
    void templateReferencedByLinkTier() {
        assertEquals(LinkTypeTier.CROSS_STACK, loadContribution().linkTypeTiers().get("template.referenced_by"));
    }

    @Test
    void templateLoadsJsLinkTier() {
        assertEquals(LinkTypeTier.CROSS_STACK, loadContribution().linkTypeTiers().get("template.loads_js"));
    }

    @Test
    void ownedArtifactKindsContainsFtlTemplate() {
        assertTrue(loadContribution().ownedArtifactKinds().contains("ftl.template"));
    }
}
