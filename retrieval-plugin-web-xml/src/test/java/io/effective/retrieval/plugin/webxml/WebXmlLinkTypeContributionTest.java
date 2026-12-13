package io.effective.retrieval.plugin.webxml;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import org.junit.jupiter.api.Test;
import java.util.ServiceLoader;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class WebXmlLinkTypeContributionTest {

    private LinkTypeSemanticContribution loadContribution() {
        return ServiceLoader.load(LinkTypeSemanticContribution.class).stream()
                .map(ServiceLoader.Provider::get)
                .filter(c -> c.pluginId().equals("web-xml"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No LinkTypeSemanticContribution for web-xml found via ServiceLoader"));
    }

    @Test
    void pluginId() {
        assertEquals("web-xml", loadContribution().pluginId());
    }

    @Test
    void webHandledByLinkTier() {
        assertEquals(LinkTypeTier.CROSS_STACK, loadContribution().linkTypeTiers().get("web.handled_by"));
    }

    @Test
    void webRoutesToLinkTier() {
        assertEquals(LinkTypeTier.CROSS_STACK, loadContribution().linkTypeTiers().get("web.routes_to"));
    }

    @Test
    void declaresExactlyTwoLinkTypes() {
        assertEquals(2, loadContribution().linkTypeTiers().size());
    }

    @Test
    void undeclaredNeighbourLinkTypeHasNoTier() {
        assertNull(loadContribution().linkTypeTiers().get("handled_by"));
    }

    @Test
    void ownedArtifactKinds() {
        assertTrue(loadContribution().ownedArtifactKinds().contains("web.servlet"));
        assertTrue(loadContribution().ownedArtifactKinds().contains("web.filter"));
        assertTrue(loadContribution().ownedArtifactKinds().contains("web.listener"));
        assertTrue(loadContribution().ownedArtifactKinds().contains("web.mapping"));
        assertEquals(4, loadContribution().ownedArtifactKinds().size());
    }

    @Test
    void appendixFollowsIsExactlyTheMappingLinkAndOwned() {
        // Feature 527 (FR-002, T004): a search that seeds a servlet or filter serves its URL mappings. web.handled_by
        // is already in the frozen appendix scope, so declaring it would be refused as a baseline collision.
        assertEquals(Set.of("web.routes_to"), loadContribution().appendixFollows());
        assertTrue(new WebXmlRetrievalPlugin().descriptor().linkTypes()
                .containsAll(loadContribution().appendixFollows()));
    }
}
