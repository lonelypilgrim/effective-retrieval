package io.effective.retrieval.plugin.sql;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import org.junit.jupiter.api.Test;
import java.util.ServiceLoader;

import static org.junit.jupiter.api.Assertions.*;

class SqlSchemaLinkTypeContributionTest {

    private LinkTypeSemanticContribution loadContribution() {
        return ServiceLoader.load(LinkTypeSemanticContribution.class).stream()
                .map(ServiceLoader.Provider::get)
                .filter(c -> c.pluginId().equals("sql-schema"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No LinkTypeSemanticContribution for sql-schema found via ServiceLoader"));
    }

    @Test
    void pluginId() {
        assertEquals("sql-schema", loadContribution().pluginId());
    }

    @Test
    void tableReadByLinkTier() {
        assertEquals(LinkTypeTier.DATA_ACCESS, loadContribution().linkTypeTiers().get("table.read_by"));
    }

    @Test
    void tableWrittenByLinkTier() {
        assertEquals(LinkTypeTier.DATA_ACCESS, loadContribution().linkTypeTiers().get("table.written_by"));
    }

    @Test
    void scriptLinkTiers() {
        // Feature 509 (FR-010): both SQL script edges relate a script to a table it touches.
        assertEquals(LinkTypeTier.DATA_ACCESS, loadContribution().linkTypeTiers().get("script.creates_table"));
        assertEquals(LinkTypeTier.DATA_ACCESS, loadContribution().linkTypeTiers().get("script.references_table"));
    }

    @Test
    void declaresExactlyFourLinkTypes() {
        assertEquals(4, loadContribution().linkTypeTiers().size());
    }

    @Test
    void undeclaredNeighbourLinkTypeHasNoTier() {
        assertNull(loadContribution().linkTypeTiers().get("writes"));
    }

    @Test
    void ownedArtifactKinds() {
        assertTrue(loadContribution().ownedArtifactKinds().contains("db.table"));
        assertTrue(loadContribution().ownedArtifactKinds().contains("sql.script"));
        assertEquals(2, loadContribution().ownedArtifactKinds().size());
    }
}
