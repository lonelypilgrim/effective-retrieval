package io.effective.retrieval.plugin.properties;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import org.junit.jupiter.api.Test;
import java.util.ServiceLoader;

import static org.junit.jupiter.api.Assertions.*;

class PropertiesLinkTypeContributionTest {

    private LinkTypeSemanticContribution loadContribution() {
        return ServiceLoader.load(LinkTypeSemanticContribution.class).stream()
                .map(ServiceLoader.Provider::get)
                .filter(c -> c.pluginId().equals("properties"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No LinkTypeSemanticContribution for properties found via ServiceLoader"));
    }

    @Test
    void pluginId() {
        assertEquals("properties", loadContribution().pluginId());
    }

    @Test
    void configuresLinkTier() {
        assertEquals(LinkTypeTier.CONFIG, loadContribution().linkTypeTiers().get("configures"));
    }

    @Test
    void hasRiskLinkTier() {
        assertEquals(LinkTypeTier.WEAK, loadContribution().linkTypeTiers().get("has_risk"));
    }

    @Test
    void declaresExactlyTwoLinkTypes() {
        assertEquals(2, loadContribution().linkTypeTiers().size());
    }

    @Test
    void undeclaredNeighbourLinkTypeHasNoTier() {
        assertNull(loadContribution().linkTypeTiers().get("reads"));
    }

    @Test
    void ownedArtifactKinds() {
        assertTrue(loadContribution().ownedArtifactKinds().contains("config.property"));
        assertTrue(loadContribution().ownedArtifactKinds().contains("migration.risk"));
        assertTrue(loadContribution().ownedArtifactKinds().contains("db.table"));
        assertEquals(3, loadContribution().ownedArtifactKinds().size());
    }
}
