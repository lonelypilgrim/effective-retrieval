package io.effective.retrieval.plugin.scheduling;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import java.util.Map;
import java.util.Set;

/**
 * Feature 371 — the semantic tier for the scheduling plugin's own link type.
 *
 * <p>{@code scheduling.runs} is {@link LinkTypeTier#CROSS_STACK}: it crosses the scheduler boundary
 * (a cron trigger fired outside the application's own call graph) into the Java method it invokes.
 */
public class SchedulingLinkTypeContribution implements LinkTypeSemanticContribution {

    @Override
    public String pluginId() {
        return SchedulingRetrievalPlugin.PLUGIN_ID;
    }

    @Override
    public Map<String, LinkTypeTier> linkTypeTiers() {
        return Map.of(SchedulingLinkExtractor.LINK_TYPE, LinkTypeTier.CROSS_STACK);
    }

    @Override
    public Set<String> ownedArtifactKinds() {
        return Set.of(ScheduledMethodArtifactExtractor.KIND_SCHEDULED_METHOD,
                ScheduledMethodArtifactExtractor.KIND_QUARTZ_JOB);
    }

    /**
     * Feature 527: a search that seeds a scheduled method (or its class, when the method is unresolved) serves the
     * scheduled artifact that runs it; the appendix walks {@code scheduling.runs} in reverse.
     */
    @Override
    public Set<String> appendixFollows() {
        return Set.of(SchedulingLinkExtractor.LINK_TYPE);
    }
}
