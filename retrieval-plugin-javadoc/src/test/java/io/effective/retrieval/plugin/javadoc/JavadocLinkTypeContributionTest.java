package io.effective.retrieval.plugin.javadoc;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import org.junit.jupiter.api.Test;
import java.util.ServiceLoader;

import static org.junit.jupiter.api.Assertions.*;

class JavadocLinkTypeContributionTest {

    private LinkTypeSemanticContribution loadContribution() {
        return ServiceLoader.load(LinkTypeSemanticContribution.class).stream()
                .map(ServiceLoader.Provider::get)
                .filter(c -> c.pluginId().equals("javadoc"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No LinkTypeSemanticContribution for javadoc found via ServiceLoader"));
    }

    @Test
    void pluginId() {
        assertEquals("javadoc", loadContribution().pluginId());
    }

    @Test
    void documentsLinkTier() {
        assertEquals(LinkTypeTier.WEAK, loadContribution().linkTypeTiers().get("documents"));
    }

    @Test
    void javadocReferencesLinkTier() {
        assertEquals(LinkTypeTier.WEAK, loadContribution().linkTypeTiers().get("javadoc.references"));
    }

    @Test
    void declaresExactlyTwoLinkTypes() {
        assertEquals(2, loadContribution().linkTypeTiers().size());
    }

    @Test
    void undeclaredNeighbourLinkTypeHasNoTier() {
        assertNull(loadContribution().linkTypeTiers().get("references"));
    }

    @Test
    void ownedArtifactKinds() {
        assertTrue(loadContribution().ownedArtifactKinds().contains("javadoc.class"));
        assertTrue(loadContribution().ownedArtifactKinds().contains("javadoc.method"));
        assertEquals(2, loadContribution().ownedArtifactKinds().size());
    }
}
