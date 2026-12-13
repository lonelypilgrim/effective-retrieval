package io.effective.retrieval.plugin.spring;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import org.junit.jupiter.api.Test;
import java.util.ServiceLoader;

import static org.junit.jupiter.api.Assertions.*;

class SpringLinkTypeContributionTest {

    private LinkTypeSemanticContribution loadContribution() {
        return ServiceLoader.load(LinkTypeSemanticContribution.class).stream()
                .map(ServiceLoader.Provider::get)
                .filter(c -> c.pluginId().equals("spring-beans"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No LinkTypeSemanticContribution for spring-beans found via ServiceLoader"));
    }

    @Test
    void pluginId() {
        assertEquals("spring-beans", loadContribution().pluginId());
    }

    @Test
    void injectsLinkTier() {
        assertEquals(LinkTypeTier.STRUCTURAL_STRONG, loadContribution().linkTypeTiers().get("injects"));
    }

    @Test
    void configuredAsLinkTier() {
        assertEquals(LinkTypeTier.STRUCTURAL_MEDIUM, loadContribution().linkTypeTiers().get("configured_as"));
    }

    @Test
    void springEndpointHandledByLinkTier() {
        assertEquals(LinkTypeTier.CROSS_STACK,
                loadContribution().linkTypeTiers().get("spring.endpoint.handled_by"));
    }

    /**
     * Feature 522 (plan R4, FR-004): {@code feign.http.invokes} takes "the same tier class as the other HTTP
     * client-to-endpoint links". {@code spring.http.invokes} declares none, so neither does the new type, and the
     * registry resolves both to the same absent tier. Declaring a tier for both is a separate decision.
     */
    @Test
    void httpClientLinkTypesShareTheirTierClass() {
        assertFalse(loadContribution().linkTypeTiers().containsKey("spring.http.invokes"));
        assertFalse(loadContribution().linkTypeTiers().containsKey("feign.http.invokes"));
    }

    @Test
    void ownedArtifactKindsContainsSpringBean() {
        assertTrue(loadContribution().ownedArtifactKinds().contains("spring.bean"));
    }
}
