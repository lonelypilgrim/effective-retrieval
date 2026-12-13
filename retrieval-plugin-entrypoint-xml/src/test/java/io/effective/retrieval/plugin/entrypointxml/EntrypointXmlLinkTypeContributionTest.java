package io.effective.retrieval.plugin.entrypointxml;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import org.junit.jupiter.api.Test;
import java.util.ServiceLoader;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class EntrypointXmlLinkTypeContributionTest {

    private LinkTypeSemanticContribution loadContribution() {
        return ServiceLoader.load(LinkTypeSemanticContribution.class).stream()
                .map(ServiceLoader.Provider::get)
                .filter(c -> c.pluginId().equals("entrypoint-xml"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No LinkTypeSemanticContribution for entrypoint-xml found via ServiceLoader"));
    }

    @Test
    void pluginId() {
        assertEquals("entrypoint-xml", loadContribution().pluginId());
    }

    @Test
    void profileHandledByLinkTier() {
        assertEquals(LinkTypeTier.CROSS_STACK, loadContribution().linkTypeTiers().get("entrypoint.profile.handled_by"));
    }

    @Test
    void profileServiceHandledByLinkTier() {
        assertEquals(LinkTypeTier.CROSS_STACK,
                loadContribution().linkTypeTiers().get("entrypoint.profile.service.handled_by"));
    }

    @Test
    void serviceRouteInvokesServiceLinkTier() {
        assertEquals(LinkTypeTier.CROSS_STACK,
                loadContribution().linkTypeTiers().get("entrypoint.profile.service_route.invokes_service"));
    }

    @Test
    void writesLinkTier() {
        assertEquals(LinkTypeTier.DATA_ACCESS, loadContribution().linkTypeTiers().get("writes"));
    }

    @Test
    void handlerBeanLinkTier() {
        // Feature 510: entrypoint → spring.bean leaves the XML DSL for the bean registry.
        assertEquals(LinkTypeTier.CROSS_STACK,
                loadContribution().linkTypeTiers().get("entrypoint.profile.handler_bean"));
    }

    @Test
    void declaresExactlyFiveLinkTypes() {
        assertEquals(5, loadContribution().linkTypeTiers().size());
    }

    @Test
    void appendixFollowsAreExactlyTheThreeHandlerLinksAllOwned() {
        // Feature 526 (FR-001, T005c): a route reached from its handler. The invokes_service bridge is already in the
        // frozen appendix scope and writes is a data edge, so neither is declared.
        assertEquals(Set.of("entrypoint.profile.handled_by", "entrypoint.profile.service.handled_by",
                "entrypoint.profile.handler_bean"), loadContribution().appendixFollows());
        assertTrue(new EntrypointXmlRetrievalPlugin().descriptor().linkTypes()
                .containsAll(loadContribution().appendixFollows()));
    }

    @Test
    void undeclaredNeighbourLinkTypeHasNoTier() {
        assertNull(loadContribution().linkTypeTiers().get("reads"));
    }

    @Test
    void ownedArtifactKinds() {
        assertTrue(loadContribution().ownedArtifactKinds().contains("entrypoint.profile"));
        assertTrue(loadContribution().ownedArtifactKinds().contains("entrypoint.profile.service"));
        assertTrue(loadContribution().ownedArtifactKinds().contains("entrypoint.profile.service_route"));
        assertEquals(3, loadContribution().ownedArtifactKinds().size());
    }
}
