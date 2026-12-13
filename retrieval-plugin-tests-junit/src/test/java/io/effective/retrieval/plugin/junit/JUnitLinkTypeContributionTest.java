package io.effective.retrieval.plugin.junit;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import org.junit.jupiter.api.Test;
import java.util.ServiceLoader;

import static org.junit.jupiter.api.Assertions.*;

class JUnitLinkTypeContributionTest {

    private LinkTypeSemanticContribution loadContribution() {
        return ServiceLoader.load(LinkTypeSemanticContribution.class).stream()
                .map(ServiceLoader.Provider::get)
                .filter(c -> c.pluginId().equals("tests-junit"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No LinkTypeSemanticContribution for tests-junit found via ServiceLoader"));
    }

    @Test
    void pluginId() {
        assertEquals("tests-junit", loadContribution().pluginId());
    }

    @Test
    void testsLinkTier() {
        assertEquals(LinkTypeTier.TEST, loadContribution().linkTypeTiers().get("tests"));
    }

    @Test
    void sameMethodAsLinkTier() {
        assertEquals(LinkTypeTier.TEST, loadContribution().linkTypeTiers().get("same_method_as"));
    }

    @Test
    void declaresExactlyTwoLinkTypes() {
        assertEquals(2, loadContribution().linkTypeTiers().size());
    }

    @Test
    void undeclaredNeighbourLinkTypeHasNoTier() {
        assertNull(loadContribution().linkTypeTiers().get("tested_by"));
    }

    @Test
    void ownedArtifactKinds() {
        assertTrue(loadContribution().ownedArtifactKinds().contains("test.junit.method"));
        assertEquals(1, loadContribution().ownedArtifactKinds().size());
    }
}
