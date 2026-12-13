package io.effective.retrieval.plugin.webxml;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.TestScopePredicate;
import io.effective.retrieval.core.api.plugin.RebindingContext;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Feature 477 (FR-009): the prior {@code web.*} artifacts this run did not produce because the 477 walk
 * rules exclude their file. The shrink guard (feature 337) counts these as accounted, so the upgrade from
 * 0.1.0 publishes without {@code --force}; any other loss is left for the guard to refuse.
 *
 * <p>A prior artifact qualifies only when all of these hold: it is a {@code web.*} id that is not live;
 * the prior generation attests it, with producer {@code web-xml} on the artifact and every evidence row
 * (the {@code Artifact} record requires at least one);
 * its source path is under none of this run's resolved roots (those are read with no test filter); and
 * either the path is test-scoped or a valid {@code pluginSettings.web-xml.roots} suppressed the walk.
 * Without this run's recorded scope, or without prior facts, nothing is withdrawn.
 */
final class WebXmlWithdrawals {

    private WebXmlWithdrawals() {
    }

    static Set<String> verify(List<Artifact> current, RebindingContext context) {
        WebXmlWalkScope scope = context.runState().get(WebXmlWalkScope.RUN_SLOT);
        if (scope == null || context.priorGeneration().isEmpty()) {
            return Set.of();
        }
        Set<String> live = new HashSet<>();
        current.forEach(artifact -> live.add(artifact.id()));
        Set<String> withdrawn = new LinkedHashSet<>();
        for (String id : context.priorArtifactIds()) {
            if (!id.startsWith("web.") || live.contains(id)) {
                continue;
            }
            context.priorArtifact(id)
                    .filter(WebXmlWithdrawals::owned)
                    .map(Artifact::sourceLocation)
                    .filter(path -> !scope.underResolvedRoot(path))
                    .filter(path -> scope.walkSuppressed() || TestScopePredicate.isTestSourceLocation(path))
                    .ifPresent(path -> withdrawn.add(id));
        }
        return withdrawn;
    }

    private static boolean owned(Artifact artifact) {
        return WebXmlArtifactExtractor.PRODUCER.equals(artifact.producer())
                && artifact.sourceLocation() != null && !artifact.sourceLocation().isBlank()
                && artifact.evidence().stream()
                        .allMatch(evidence -> WebXmlArtifactExtractor.PRODUCER.equals(evidence.producer()));
    }
}
