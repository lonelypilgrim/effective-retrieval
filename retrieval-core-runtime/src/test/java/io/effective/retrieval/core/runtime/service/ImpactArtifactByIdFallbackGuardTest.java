package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 327 FR-009a — the observer for {@code artifactById}, the twelfth seam operation.
 *
 * <h2>Why this took two attempts, and why the first one was wrong</h2>
 *
 * {@code enrichImpactHop} resolves each hop from the graph snapshot and consults Lucene only on a
 * miss. Stubbing {@code artifactById} to {@code Optional.empty()} left every existing test green,
 * including the golden envelopes — {@code impact-bothmiss-defensive} is by construction a case where
 * BOTH sources miss, so an empty fallback changes nothing there.
 *
 * <p>The first attempt to force a miss removed an artifact from the snapshot's artifact set while
 * keeping its link. That fails: {@code InMemoryGraphSnapshot} <b>drops dangling links</b> (feature
 * 268, {@code InMemoryGraphSnapshot.java:162-176}), so removing the artifact removes the hop with it.
 * Snapshots loaded from disk are no different — {@code GraphSnapshotStore.load} builds through the
 * same {@code Builder} — which also rules out the "hand-authored corrupt snapshot file" route this
 * feature briefly filed as a successor.
 *
 * <p>That made the branch look unreachable. It is not. {@code GraphSnapshot} is a plain interface
 * with many test doubles in this repository, and a <b>delegating</b> double can resolve links
 * normally while declining to resolve one artifact — a state the builder cannot produce but the
 * interface plainly permits. The conclusion "no test can fix that" was wrong; only the *fixture
 * strategy* was.
 *
 * <p>So the fallback is not dead code: it is the branch that keeps impact honest when a snapshot
 * implementation resolves adjacency but not identity. Verified RED with {@code artifactById} stubbed
 * to {@code Optional.empty()} — transcript in {@code specs/327-retrieval-service-read/evidence.md}.
 */
class ImpactArtifactByIdFallbackGuardTest {

    @TempDir
    Path projectRoot;

    @Test
    void theLuceneFallbackSuppliesKindAndNameWhenTheSnapshotCannotResolveAHop() {
        RetrievalService service = ImpactGuardFixture.origin().kindTierPair()
                .index(projectRoot, new HidingGraphSnapshotStore(ImpactGuardFixture.DECLARED_CALLER_ID));

        ImpactResult result = service.impact(ImpactGuardFixture.ORIGIN_ID);

        ImpactHop hop = result.impacted().stream()
                .filter(h -> ImpactGuardFixture.DECLARED_CALLER_ID.equals(h.artifactId()))
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "the hop must still be discovered — only artifact() is hidden, links are intact"));

        assertThat(hop.artifactKind())
                .as("the Lucene fallback supplies the real kind; with artifactById stubbed empty this "
                        + "reads the defensive \"unknown\" sentinel instead")
                .isEqualTo(ImpactGuardFixture.DECLARED_KIND);
        assertThat(hop.name())
                .as("and the real name, rather than the artifactId the both-miss branch substitutes")
                .isNotEqualTo(ImpactGuardFixture.DECLARED_CALLER_ID);
    }

    @Test
    void aHopTheSnapshotCanResolveNeverConsultsTheFallback() {
        // Negative control: with nothing hidden, the same assertions hold via the snapshot, so a
        // guard that passed only because Lucene answers everything would not look like a pass here.
        RetrievalService service = ImpactGuardFixture.origin().kindTierPair().index(projectRoot);

        ImpactResult result = service.impact(ImpactGuardFixture.ORIGIN_ID);

        assertThat(result.impacted()).extracting(ImpactHop::artifactKind)
                .as("both hops resolve straight from the snapshot")
                .containsExactlyInAnyOrder(ImpactGuardFixture.DECLARED_KIND, "custom.widget");
    }

    /** Wraps the real store so the loaded snapshot resolves everything except one artifact id. */
    private static final class HidingGraphSnapshotStore extends GraphSnapshotStore {
        private final String hiddenId;

        private HidingGraphSnapshotStore(String hiddenId) {
            this.hiddenId = hiddenId;
        }

        @Override
        public GraphSnapshot load(Path path) {
            return new HidingSnapshot(super.load(path), hiddenId);
        }
    }

    /**
     * Delegates every operation except {@link #artifact(String)}, which returns empty for one id.
     * Adjacency is untouched, so the hop is discovered exactly as it would be normally — the state
     * the in-memory builder cannot produce, and the only way to reach the fallback.
     */
    private record HidingSnapshot(GraphSnapshot delegate, String hiddenId) implements GraphSnapshot {

        @Override
        public Optional<Artifact> artifact(String id) {
            return hiddenId.equals(id) ? Optional.empty() : delegate.artifact(id);
        }

        @Override
        public String schemaVersion() {
            return delegate.schemaVersion();
        }

        @Override
        public String artifactGenerationId() {
            return delegate.artifactGenerationId();
        }

        @Override
        public String graphGenerationId() {
            return delegate.graphGenerationId();
        }

        @Override
        public long artifactCount() {
            return delegate.artifactCount();
        }

        @Override
        public long linkCount() {
            return delegate.linkCount();
        }

        @Override
        public boolean exists(String id) {
            return delegate.exists(id);
        }

        @Override
        public Iterable<Artifact> artifacts() {
            return delegate.artifacts();
        }

        @Override
        public Iterable<String> neighborsOut(String id) {
            return delegate.neighborsOut(id);
        }

        @Override
        public Iterable<String> neighborsIn(String id) {
            return delegate.neighborsIn(id);
        }

        @Override
        public Iterable<Link> linksFrom(String id) {
            return delegate.linksFrom(id);
        }

        @Override
        public Iterable<Link> linksTo(String id) {
            return delegate.linksTo(id);
        }

        @Override
        public Iterable<Link> linksUnboundedScan() {
            return delegate.linksUnboundedScan();
        }

        @Override
        public List<Link> droppedLinks() {
            return delegate.droppedLinks();
        }
    }
}
