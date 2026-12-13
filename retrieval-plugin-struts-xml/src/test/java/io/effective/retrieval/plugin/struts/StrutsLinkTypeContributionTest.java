package io.effective.retrieval.plugin.struts;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import org.junit.jupiter.api.Test;
import java.util.ServiceLoader;

import static org.junit.jupiter.api.Assertions.*;

class StrutsLinkTypeContributionTest {

    private LinkTypeSemanticContribution loadContribution() {
        return ServiceLoader.load(LinkTypeSemanticContribution.class).stream()
                .map(ServiceLoader.Provider::get)
                .filter(c -> c.pluginId().equals("struts-xml"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No LinkTypeSemanticContribution for struts-xml found via ServiceLoader"));
    }

    @Test
    void pluginId() {
        assertEquals("struts-xml", loadContribution().pluginId());
    }

    @Test
    void rendersTemplateLinkTier() {
        assertEquals(LinkTypeTier.CROSS_STACK, loadContribution().linkTypeTiers().get("renders_template"));
    }

    @Test
    void usesBeanLinkTier() {
        assertEquals(LinkTypeTier.STRUCTURAL_MEDIUM, loadContribution().linkTypeTiers().get("bean.backs_action"));
    }

    @Test
    void ownedArtifactKindsContainsStrutsAction() {
        assertTrue(loadContribution().ownedArtifactKinds().contains("struts.action"));
    }
}
