package io.effective.retrieval.plugin.jpa;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import org.junit.jupiter.api.Test;
import java.util.ServiceLoader;

import static org.junit.jupiter.api.Assertions.*;

class JpaHibernateLinkTypeContributionTest {

    private LinkTypeSemanticContribution loadContribution() {
        return ServiceLoader.load(LinkTypeSemanticContribution.class).stream()
                .map(ServiceLoader.Provider::get)
                .filter(c -> c.pluginId().equals("jpa-hibernate"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No LinkTypeSemanticContribution for jpa-hibernate found via ServiceLoader"));
    }

    @Test
    void pluginId() {
        assertEquals("jpa-hibernate", loadContribution().pluginId());
    }

    @Test
    void mapsToLinkTier() {
        assertEquals(LinkTypeTier.DATA_ACCESS, loadContribution().linkTypeTiers().get("maps_to"));
    }

    @Test
    void declaresExactlyOneLinkType() {
        assertEquals(1, loadContribution().linkTypeTiers().size());
    }

    @Test
    void undeclaredNeighbourLinkTypeHasNoTier() {
        assertNull(loadContribution().linkTypeTiers().get("references_entity"));
    }

    @Test
    void ownedArtifactKinds() {
        assertTrue(loadContribution().ownedArtifactKinds().contains("jpa.entity"));
        assertTrue(loadContribution().ownedArtifactKinds().contains("db.table"));
        assertEquals(2, loadContribution().ownedArtifactKinds().size());
    }
}
