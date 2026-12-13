package io.effective.retrieval.plugin.liquibase;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import org.junit.jupiter.api.Test;
import java.util.ServiceLoader;

import static org.junit.jupiter.api.Assertions.*;

class LiquibaseLinkTypeContributionTest {

    private LinkTypeSemanticContribution loadContribution() {
        return ServiceLoader.load(LinkTypeSemanticContribution.class).stream()
                .map(ServiceLoader.Provider::get)
                .filter(c -> c.pluginId().equals("liquibase"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No LinkTypeSemanticContribution for liquibase found via ServiceLoader"));
    }

    @Test
    void pluginId() {
        assertEquals("liquibase", loadContribution().pluginId());
    }

    @Test
    void changesetCreatesTableLinkTier() {
        assertEquals(LinkTypeTier.DATA_ACCESS, loadContribution().linkTypeTiers().get("changeset.creates_table"));
    }

    @Test
    void declaresExactlyOneLinkType() {
        assertEquals(1, loadContribution().linkTypeTiers().size());
    }

    @Test
    void undeclaredNeighbourLinkTypeHasNoTier() {
        assertNull(loadContribution().linkTypeTiers().get("table.written_by"));
    }

    @Test
    void ownedArtifactKinds() {
        assertTrue(loadContribution().ownedArtifactKinds().contains("db.table"));
        assertTrue(loadContribution().ownedArtifactKinds().contains("liquibase.changeset"));
        assertEquals(2, loadContribution().ownedArtifactKinds().size());
    }
}
