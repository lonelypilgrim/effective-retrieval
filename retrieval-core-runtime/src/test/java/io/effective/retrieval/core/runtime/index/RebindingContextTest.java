package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ParseRunState;
import io.effective.retrieval.core.api.plugin.RebindingContext;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RebindingContextTest {
    private static final String OLD = "fixture:old";
    private static final String NEW = "fixture:new";
    private static final String PATH = "src/Mapper.java";
    private static final Evidence EVIDENCE = new Evidence("fixture", PATH, 4, 4, "", "Fixture", Confidence.EXACT);

    @Test
    void absentAttestationAllowsLegacyIdsButNoExactClaims() {
        var run = ParseRunState.create();
        var context = new RebindingContext(Set.of(OLD), Set.of(PATH), run, null);
        var plugin = new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                throw new AssertionError("A legacy rebind override does not depend on its descriptor.");
            }

            @Override
            public Set<String> reboundArtifactIds(List<Artifact> current, Set<String> prior) {
                assertThat(current).extracting(Artifact::id).containsExactly(NEW);
                return prior.contains(OLD) ? Set.of(OLD) : Set.of();
            }
        };

        assertThat(plugin.reboundArtifactIds(List.of(artifact(NEW)), context)).containsExactly(OLD);
        assertThat(context.priorGeneration()).isEmpty();
        assertThat(context.priorArtifact(OLD)).isEmpty();
        assertThat(context.priorOutgoing(OLD)).isEmpty();
        assertThat(context.changedPaths()).containsExactly(PATH);
        assertThat(context.runState()).isSameAs(run);
    }

    @Test
    void onlyAttestedIdsAndCompleteAdjacencyAreAvailable() {
        var exact = context(List.of(link(OLD)));
        var empty = context(List.of());
        var tooMany = context(Collections.nCopies(1025, link(OLD)));
        var wrongSource = context(List.of(link(NEW)));

        assertThat(exact.priorGeneration()).contains("fixture-gen");
        assertThat(exact.priorArtifact(OLD)).contains(artifact(OLD));
        assertThat(exact.priorArtifact(NEW)).isEmpty();
        assertThat(exact.priorOutgoing(NEW)).isEmpty();
        assertThat(exact.priorOutgoing(OLD)).contains(List.of(link(OLD)));
        assertThat(empty.priorOutgoing(OLD)).contains(List.of());
        assertThat(tooMany.priorOutgoing(OLD)).isEmpty();
        assertThat(wrongSource.priorOutgoing(OLD)).isEmpty();
    }

    private static RebindingContext context(List<Link> links) {
        return new RebindingContext(Set.of(OLD), Set.of(PATH), ParseRunState.create(),
                new RebindingContext.PriorFacts() {
                    @Override
                    public String generation() {
                        return "fixture-gen";
                    }

                    @Override
                    public Optional<Artifact> artifact(String id) {
                        return Optional.of(RebindingContextTest.artifact(id));
                    }

                    @Override
                    public Iterable<Link> linksFrom(String id) {
                        return links;
                    }
                });
    }

    private static Artifact artifact(String id) {
        return new Artifact(id, "fixture", "root", id, id, id, id, PATH, Map.of(), "fixture",
                "fixture-gen", List.of(EVIDENCE));
    }

    private static Link link(String source) {
        return new Link(source + ":reads:" + NEW, source, NEW, "reads", Confidence.EXACT, "Fixture",
                Map.of(), "fixture", "fixture-gen", List.of(EVIDENCE));
    }
}
