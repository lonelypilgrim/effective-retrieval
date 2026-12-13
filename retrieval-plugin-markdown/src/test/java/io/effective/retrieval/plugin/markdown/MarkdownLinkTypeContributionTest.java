package io.effective.retrieval.plugin.markdown;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import org.junit.jupiter.api.Test;
import java.util.ServiceLoader;

import static org.junit.jupiter.api.Assertions.*;

class MarkdownLinkTypeContributionTest {

    private LinkTypeSemanticContribution loadContribution() {
        return ServiceLoader.load(LinkTypeSemanticContribution.class).stream()
                .map(ServiceLoader.Provider::get)
                .filter(c -> c.pluginId().equals("markdown"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No LinkTypeSemanticContribution for markdown found via ServiceLoader"));
    }

    @Test
    void pluginId() {
        assertEquals("markdown", loadContribution().pluginId());
    }

    @Test
    void docContainsLinkTier() {
        assertEquals(LinkTypeTier.WEAK, loadContribution().linkTypeTiers().get("doc.contains"));
    }

    @Test
    void docReferencesLinkTier() {
        assertEquals(LinkTypeTier.WEAK, loadContribution().linkTypeTiers().get("doc.references"));
    }

    @Test
    void declaresExactlyTwoLinkTypes() {
        assertEquals(2, loadContribution().linkTypeTiers().size());
    }

    @Test
    void undeclaredNeighbourLinkTypeHasNoTier() {
        assertNull(loadContribution().linkTypeTiers().get("doc.superseded_by"));
    }

    @Test
    void ownedArtifactKinds() {
        assertTrue(loadContribution().ownedArtifactKinds().contains("doc.file"));
        assertTrue(loadContribution().ownedArtifactKinds().contains("doc.section"));
        assertEquals(2, loadContribution().ownedArtifactKinds().size());
    }
}
