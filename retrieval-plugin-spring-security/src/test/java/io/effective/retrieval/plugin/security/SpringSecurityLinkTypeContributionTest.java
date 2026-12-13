package io.effective.retrieval.plugin.security;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import org.junit.jupiter.api.Test;
import java.util.ServiceLoader;

import static org.junit.jupiter.api.Assertions.*;

class SpringSecurityLinkTypeContributionTest {

    private LinkTypeSemanticContribution loadContribution() {
        return ServiceLoader.load(LinkTypeSemanticContribution.class).stream()
                .map(ServiceLoader.Provider::get)
                .filter(c -> c.pluginId().equals("spring-security"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No LinkTypeSemanticContribution for spring-security found via ServiceLoader"));
    }

    @Test
    void pluginId() {
        assertEquals("spring-security", loadContribution().pluginId());
    }

    @Test
    void securityProtectsLinkTier() {
        assertEquals(LinkTypeTier.CONFIG, loadContribution().linkTypeTiers().get("security.protects"));
    }

    @Test
    void ownedArtifactKindsContainsSecurityRule() {
        assertTrue(loadContribution().ownedArtifactKinds().contains("security.rule"));
    }
}
