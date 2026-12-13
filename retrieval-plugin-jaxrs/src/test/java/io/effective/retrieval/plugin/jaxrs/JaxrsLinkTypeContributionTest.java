package io.effective.retrieval.plugin.jaxrs;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import org.junit.jupiter.api.Test;
import java.util.ServiceLoader;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class JaxrsLinkTypeContributionTest {

    private LinkTypeSemanticContribution loadContribution() {
        return ServiceLoader.load(LinkTypeSemanticContribution.class).stream()
                .map(ServiceLoader.Provider::get)
                .filter(c -> c.pluginId().equals("jaxrs"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No LinkTypeSemanticContribution for jaxrs found via ServiceLoader"));
    }

    @Test
    void pluginId() {
        assertEquals("jaxrs", loadContribution().pluginId());
    }

    @Test
    void endpointHandledByLinkTier() {
        assertEquals(LinkTypeTier.CROSS_STACK, loadContribution().linkTypeTiers().get("jaxrs.endpoint.handled_by"));
    }

    @Test
    void endpointMountedUnderLinkTier() {
        assertEquals(LinkTypeTier.STRUCTURAL_MEDIUM, loadContribution().linkTypeTiers().get("jaxrs.endpoint.mounted_under"));
    }

    @Test
    void declaresExactlyTwoLinkTypes() {
        assertEquals(2, loadContribution().linkTypeTiers().size());
    }

    @Test
    void undeclaredNeighbourLinkTypeHasNoTier() {
        assertNull(loadContribution().linkTypeTiers().get("calls"));
    }

    @Test
    void ownedArtifactKinds() {
        assertTrue(loadContribution().ownedArtifactKinds().contains("jaxrs.endpoint"));
        assertTrue(loadContribution().ownedArtifactKinds().contains("jaxrs.application"));
        assertEquals(2, loadContribution().ownedArtifactKinds().size());
    }

    @Test
    void appendixFollowsIsExactlyTheEndpointHandlerLinkAndOwned() {
        // Feature 527 (FR-001, T003): a search that seeds a resource method serves the endpoint it handles. The mount
        // link nests an endpoint under its application root; it is not a handler link, so it is not declared.
        assertEquals(Set.of("jaxrs.endpoint.handled_by"), loadContribution().appendixFollows());
        assertTrue(new JaxrsRetrievalPlugin().descriptor().linkTypes()
                .containsAll(loadContribution().appendixFollows()));
    }
}
