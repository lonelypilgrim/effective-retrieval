package io.effective.retrieval.plugin.springdata;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import org.junit.jupiter.api.Test;
import java.util.ServiceLoader;

import static org.junit.jupiter.api.Assertions.*;

class SpringDataJpaLinkTypeContributionTest {

    private LinkTypeSemanticContribution loadContribution() {
        return ServiceLoader.load(LinkTypeSemanticContribution.class).stream()
                .map(ServiceLoader.Provider::get)
                .filter(c -> c.pluginId().equals("spring-data-jpa"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No LinkTypeSemanticContribution for spring-data-jpa found via ServiceLoader"));
    }

    @Test
    void pluginId() {
        assertEquals("spring-data-jpa", loadContribution().pluginId());
    }

    @Test
    void queriesEntityLinkTier() {
        assertEquals(LinkTypeTier.DATA_ACCESS, loadContribution().linkTypeTiers().get("queries_entity"));
    }

    @Test
    void repositoryForEntityLinkTier() {
        assertEquals(LinkTypeTier.DATA_ACCESS, loadContribution().linkTypeTiers().get("repository_for_entity"));
    }

    @Test
    void declaresExactlyTwoLinkTypes() {
        assertEquals(2, loadContribution().linkTypeTiers().size());
    }

    @Test
    void undeclaredNeighbourLinkTypeHasNoTier() {
        assertNull(loadContribution().linkTypeTiers().get("maps_to"));
    }

    @Test
    void ownedArtifactKinds() {
        assertTrue(loadContribution().ownedArtifactKinds().contains("springdata.repository"));
        assertEquals(1, loadContribution().ownedArtifactKinds().size());
    }
}
