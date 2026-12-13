package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.ParseRunState;
import io.effective.retrieval.core.api.plugin.RebindingContext;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

final class PriorArtifactRebinding implements RebindingContext.PriorFacts {
    private final Path file;
    private final GraphSnapshotStore store;
    private final String generation;
    private Optional<GraphSnapshot> snapshot;

    private PriorArtifactRebinding(Path file, GraphSnapshotStore store, String generation) {
        this.file = file;
        this.store = store;
        this.generation = generation;
    }

    static Set<String> collect(List<RetrievalPlugin> plugins, List<Artifact> artifacts,
            Set<String> priorIds, ParseRunState state, ChangeDetector.ChangeSet changes,
            GenerationPublication.State prior, Path graph, GraphSnapshotStore store) {
        Set<String> rebound = new LinkedHashSet<>();
        if (priorIds.isEmpty()) {
            return rebound;
        }
        Set<String> changed = new LinkedHashSet<>(changes.added());
        changed.addAll(changes.modified());
        changed.addAll(changes.deleted());
        var context = new RebindingContext(priorIds, changed, state,
                prior.attributionEligible() && prior.generation() != null
                        ? new PriorArtifactRebinding(graph, store, prior.generation()) : null);
        var union = Collections.unmodifiableList(artifacts);
        for (RetrievalPlugin plugin : plugins) {
            rebound.addAll(plugin.reboundArtifactIds(union, context));
        }
        return rebound;
    }

    @Override
    public String generation() {
        return generation;
    }

    @Override
    public Optional<Artifact> artifact(String id) {
        return snapshot().flatMap(graph -> graph.artifact(id));
    }

    @Override
    public Iterable<Link> linksFrom(String id) {
        return snapshot().map(graph -> graph.linksFrom(id)).orElseGet(List::of);
    }

    private Optional<GraphSnapshot> snapshot() {
        if (snapshot == null) {
            try {
                GraphSnapshot loaded = store.load(file);
                snapshot = Optional.of(loaded).filter(graph -> generation.equals(graph.graphGenerationId())
                        && generation.equals(graph.artifactGenerationId()));
            } catch (RuntimeException ex) {
                snapshot = Optional.empty();
            }
        }
        return snapshot;
    }
}
