package io.effective.retrieval.graph.snapshot;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.graph.snapshot.testutil.MigrationFixtures;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.List;
import java.util.NoSuchElementException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SourceLocationLookupTest {
    private final GraphSnapshotStore store = new GraphSnapshotStore();

    private static Artifact at(String id, String path) {
        Artifact a = MigrationFixtures.artifact("node:" + id);
        return new Artifact(a.id(), a.kind(), a.module(), a.name(), a.qualifiedName(), a.summary(),
                "", path, a.fields(), a.producer(), a.generationId(), a.evidence());
    }

    private GraphSnapshot build(Artifact... artifacts) {
        return store.build("g", "g", List.of(artifacts), List.of());
    }

    @Test
    void unknownBackendNeverFallsBackToScan() {
        GraphSnapshot old = (GraphSnapshot) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{GraphSnapshot.class}, (self, method, args) -> {
                    if (method.isDefault()) return InvocationHandler.invokeDefault(self, method, args);
                    throw new AssertionError(method);
                });
        assertThat(old.artifactsAtSource("A")).isEmpty();
    }

    @Test
    void missingLocationIsDistinctFromUnsupported() {
        GraphSnapshot graph = build(at("none", null), at("spaces", "  "), at("actual", "A"));
        assertThat(graph.artifactsAtSource(null).orElseThrow()).isEmpty();
        for (String missing : List.of("a", " A", "A ", "A/", "B", "", "  ")) {
            assertThat(graph.artifactsAtSource(missing).orElseThrow()).isEmpty();
        }
        assertThat(build().artifactsAtSource("A").orElseThrow()).isEmpty();
        assertThat(graph.artifactsAtSource("A").orElseThrow()).containsExactly(at("actual", "A"));
    }

    @Test
    void collisionsPreserveInsertionOrderAcrossReload(@TempDir Path root) {
        String a = "root/Aa";
        String b = "root/BB";
        assertThat(a.hashCode()).isEqualTo(b.hashCode());
        Artifact first = at("z", a);
        Artifact second = at("a", a);
        Artifact other = at("b", b);
        Artifact last = at("c", a);
        GraphSnapshot graph = build(first, other, second, last);
        Path path = root.resolve("snapshot.json");
        store.save(path, graph);
        GraphSnapshot loaded = new GraphSnapshotStore().load(path);
        assertThat(loaded).isNotSameAs(graph);
        for (GraphSnapshot snapshot : List.of(graph, loaded)) {
            Iterable<Artifact> matches = snapshot.artifactsAtSource(a).orElseThrow();
            assertThat(matches).containsExactly(first, second, last);
            assertThat(snapshot.artifactsAtSource(b).orElseThrow()).containsExactly(other);
            var left = matches.iterator();
            var right = matches.iterator();
            assertThat(left.next()).isEqualTo(first);
            assertThat(left.next()).isEqualTo(second);
            assertThat(right.next()).isEqualTo(first);
            assertThatThrownBy(right::remove).isInstanceOf(UnsupportedOperationException.class);
            assertThat(left.next()).isEqualTo(last);
            assertThat(left.hasNext()).isFalse();
            assertThatThrownBy(left::next).isInstanceOf(NoSuchElementException.class);
            assertThat(matches).containsExactly(first, second, last);
        }
    }

    @Test
    void capturedIterableDoesNotFollowAReplacementGraph() {
        var first = build(at("first", "A")).artifactsAtSource("A").orElseThrow();
        var second = build(at("second", "A")).artifactsAtSource("A").orElseThrow();
        assertThat(first).containsExactly(at("first", "A"));
        assertThat(second).containsExactly(at("second", "A"));
    }

    @Test
    void noMaterializationBeyondConsumedHandle() {
        InMemoryGraphSnapshot graph = (InMemoryGraphSnapshot) build(at("one", "A"), at("two", "A"));
        // Poison a column on this isolated fixture. Eager reconstruction would fail on the first read.
        graph.artifactNames[1] = null;
        var it = graph.artifactsAtSource("A").orElseThrow().iterator();
        assertThat(it.next()).isEqualTo(at("one", "A"));
        assertThat(it.hasNext()).isTrue();
        assertThatThrownBy(it::next).isInstanceOf(IllegalArgumentException.class);
    }
}
