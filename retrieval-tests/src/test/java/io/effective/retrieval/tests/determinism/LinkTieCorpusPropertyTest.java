package io.effective.retrieval.tests.determinism;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.index.CanonicalLinkOrder;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.ServiceLoader;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 462 (ROADMAP #68, FR-005): over the actual link populations of the in-repo fixture corpora
 * (all ServiceLoader plugins), the link union handed to the snapshot build is in
 * {@link CanonicalLinkOrder#ORDER}, and any two links that order leaves tied are equal records, so
 * arrival order cannot reach a merged survivor. The populations must contain six-key ties, or the
 * second half would hold vacuously.
 */
class LinkTieCorpusPropertyTest {

    private static final List<String> FIXTURES = List.of("chain", "callsite-groundtruth", "scorecard");

    private static final class CapturingStore extends GraphSnapshotStore {
        private final List<List<Link>> inputs = new ArrayList<>();

        @Override
        public GraphSnapshot build(String artifactGenerationId, String generationId,
                Collection<Artifact> artifacts, Collection<Link> links) {
            inputs.add(List.copyOf(links));
            return super.build(artifactGenerationId, generationId, artifacts, links);
        }
    }

    private static void copyTree(Path source, Path target) throws IOException {
        try (Stream<Path> walk = Files.walk(source)) {
            for (Path p : (Iterable<Path>) walk::iterator) {
                Path t = target.resolve(source.relativize(p).toString());
                if (Files.isDirectory(p)) {
                    Files.createDirectories(t);
                } else {
                    Files.copy(p, t);
                }
            }
        }
    }

    private static List<Link> buildInput(Path root) {
        List<RetrievalPlugin> plugins = ServiceLoader.load(RetrievalPlugin.class).stream()
                .map(ServiceLoader.Provider::get).toList();
        CapturingStore store = new CapturingStore();
        new IndexingCoordinator(new LuceneArtifactSearch(), store, new IndexingManifestStore(), plugins).index(root);
        assertThat(store.inputs).as("one snapshot build for %s", root).hasSize(1);
        return store.inputs.get(0);
    }

    private static boolean sixKeyTie(Link a, Link b) {
        return a.sourceId().equals(b.sourceId()) && a.type().equals(b.type()) && a.targetId().equals(b.targetId())
                && a.id().equals(b.id()) && a.producer().equals(b.producer()) && a.reason().equals(b.reason());
    }

    @Test
    void everyTieLeftByTheCanonicalOrderIsAnEqualRecord(@TempDir Path work) throws IOException {
        List<Path> corpora = new ArrayList<>();
        for (String fixture : FIXTURES) {
            Path copy = work.resolve(fixture);
            copyTree(Path.of("src/test/resources/fixtures", fixture), copy);
            corpora.add(copy);
        }
        Path tie = work.resolve("locale-tie");
        LinkTieFullVsIncrementalTest.seed(tie);
        corpora.add(tie);

        int sixKeyTies = 0;
        int unequalSixKeyTies = 0;
        for (Path corpus : corpora) {
            List<Link> input = buildInput(corpus);
            assertThat(input).as("%s has links", corpus.getFileName()).isNotEmpty();
            assertThat(input).as("%s build input is in canonical order", corpus.getFileName())
                    .isSortedAccordingTo(CanonicalLinkOrder.ORDER);
            for (int i = 1; i < input.size(); i++) {
                Link previous = input.get(i - 1);
                Link current = input.get(i);
                if (sixKeyTie(previous, current)) {
                    sixKeyTies++;
                    if (!previous.equals(current)) {
                        unequalSixKeyTies++;
                    }
                }
                if (CanonicalLinkOrder.ORDER.compare(previous, current) == 0) {
                    assertThat(current).as("canonical tie in %s", corpus.getFileName()).isEqualTo(previous);
                }
            }
        }
        assertThat(sixKeyTies).as("six-key ties exist, so the property is not vacuous").isPositive();
        assertThat(unequalSixKeyTies).as("some six-key ties differ, which only the total order resolves")
                .isPositive();
    }
}
