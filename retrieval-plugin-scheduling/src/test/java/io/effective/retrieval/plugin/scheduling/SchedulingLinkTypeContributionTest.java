package io.effective.retrieval.plugin.scheduling;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import org.junit.jupiter.api.Test;
import java.util.ServiceLoader;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class SchedulingLinkTypeContributionTest {

    private LinkTypeSemanticContribution loadContribution() {
        return ServiceLoader.load(LinkTypeSemanticContribution.class).stream()
                .map(ServiceLoader.Provider::get)
                .filter(c -> c.pluginId().equals("scheduling"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No LinkTypeSemanticContribution for scheduling found via ServiceLoader"));
    }

    @Test
    void pluginId() {
        assertEquals("scheduling", loadContribution().pluginId());
    }

    @Test
    void schedulingRunsLinkTier() {
        assertEquals(LinkTypeTier.CROSS_STACK, loadContribution().linkTypeTiers().get("scheduling.runs"));
    }

    @Test
    void declaresExactlyOneLinkType() {
        assertEquals(1, loadContribution().linkTypeTiers().size());
    }

    @Test
    void undeclaredNeighbourLinkTypeHasNoTier() {
        assertNull(loadContribution().linkTypeTiers().get("calls"));
    }

    @Test
    void ownedArtifactKinds() {
        assertTrue(loadContribution().ownedArtifactKinds().contains("scheduling.scheduled_method"));
        assertTrue(loadContribution().ownedArtifactKinds().contains("scheduling.quartz_job"));
        assertEquals(2, loadContribution().ownedArtifactKinds().size());
    }

    @Test
    void appendixFollowsIsExactlyTheRunsLinkAndOwned() {
        // Feature 527 (FR-003, T005): a search that seeds a scheduled method (or its class, for an unresolved method)
        // serves the scheduled artifact that runs it.
        assertEquals(Set.of("scheduling.runs"), loadContribution().appendixFollows());
        assertTrue(new SchedulingRetrievalPlugin().descriptor().linkTypes()
                .containsAll(loadContribution().appendixFollows()));
    }
}
