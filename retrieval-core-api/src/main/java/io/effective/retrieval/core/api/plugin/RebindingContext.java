package io.effective.retrieval.core.api.plugin;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Read-only prior facts and current inputs for an exact cross-file withdrawal. */
public final class RebindingContext {
    private static final int MAX_OUTGOING = 1024;

    private final Set<String> priorArtifactIds;
    private final Set<String> changedPaths;
    private final ParseRunState runState;
    private final PriorFacts prior;

    public RebindingContext(Set<String> priorArtifactIds, Set<String> changedPaths, ParseRunState runState,
            PriorFacts prior) {
        this.priorArtifactIds = Collections.unmodifiableSet(priorArtifactIds);
        this.changedPaths = Set.copyOf(changedPaths);
        this.runState = Objects.requireNonNull(runState);
        this.prior = prior;
    }

    public Set<String> priorArtifactIds() {
        return priorArtifactIds;
    }

    public Set<String> changedPaths() {
        return changedPaths;
    }

    public ParseRunState runState() {
        return runState;
    }

    public Optional<String> priorGeneration() {
        return Optional.ofNullable(prior).map(PriorFacts::generation);
    }

    public Optional<Artifact> priorArtifact(String id) {
        if (prior == null || !priorArtifactIds.contains(id)) {
            return Optional.empty();
        }
        return prior.artifact(id).filter(artifact -> id.equals(artifact.id()));
    }

    /** Empty optional means the whole adjacency could not be attested within the bound. */
    public Optional<List<Link>> priorOutgoing(String id) {
        if (priorArtifact(id).isEmpty()) {
            return Optional.empty();
        }
        List<Link> links = new ArrayList<>();
        for (Link link : prior.linksFrom(id)) {
            if (links.size() >= MAX_OUTGOING || !id.equals(link.sourceId())) {
                return Optional.empty();
            }
            links.add(link);
        }
        return Optional.of(List.copyOf(links));
    }

    /** Supplied by the runtime only for a verified serving generation. */
    public interface PriorFacts {
        String generation();
        Optional<Artifact> artifact(String id);
        Iterable<Link> linksFrom(String id);
    }
}
