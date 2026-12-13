package io.effective.retrieval.core.runtime.explain;

import static io.effective.retrieval.core.runtime.service.ReverseHopWalkFixture.CALLEE;
import static io.effective.retrieval.core.runtime.service.ReverseHopWalkFixture.CALLER;
import static io.effective.retrieval.core.runtime.service.ReverseHopWalkFixture.LINK_FILE;
import static io.effective.retrieval.core.runtime.service.ReverseHopWalkFixture.M1;
import static io.effective.retrieval.core.runtime.service.ReverseHopWalkFixture.M2;
import static io.effective.retrieval.core.runtime.service.ReverseHopWalkFixture.M3;
import static io.effective.retrieval.core.runtime.service.ReverseHopWalkFixture.N1;
import static io.effective.retrieval.core.runtime.service.ReverseHopWalkFixture.N2;
import static io.effective.retrieval.core.runtime.service.ReverseHopWalkFixture.N3;
import static io.effective.retrieval.core.runtime.service.ReverseHopWalkFixture.P1;
import static io.effective.retrieval.core.runtime.service.ReverseHopWalkFixture.P3;
import static io.effective.retrieval.core.runtime.service.ReverseHopWalkFixture.Q1;
import static io.effective.retrieval.core.runtime.service.ReverseHopWalkFixture.Q2;
import static io.effective.retrieval.core.runtime.service.ReverseHopWalkFixture.stored;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.plugin.LinkFieldProjection;
import io.effective.retrieval.core.runtime.explain.ReverseHopProofs.Cited;
import io.effective.retrieval.core.runtime.service.ReverseHopWalkFixture;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 530 (FR-002..FR-004, FR-010, FR-012; US2): a hop crossed against its link carries {@code reversed}, hops
 * stay in walk order and chain head to tail, antiparallel twins are told apart, and a hop whose link cannot be
 * identified keeps the defensive shape.
 */
class ExplainRelatedReverseMarkerTest {

    @TempDir
    Path root;

    private ReverseHopProofs proofs() {
        return new ReverseHopProofs(root, LinkFieldProjection.NONE);
    }

    @Test
    void onlyAHopCrossedAgainstItsLinkIsMarkedReversed() {
        ReverseHopProofs proofs = proofs();

        assertThat(proofs.onlyHop(proofs.explain(CALLEE, CALLER, "reverse", 1, 3)).reversed()).isTrue();
        assertThat(proofs.onlyHop(proofs.explain(CALLER, CALLEE, "forward", 1, 3)).reversed()).isFalse();
    }

    @Test
    void aBothPathForwardThenBackwardMarksOnlyTheBackwardHopAndStillChains() {
        ProofTrace trace = proofs().explain(M1, M3, "both", 2, 3);

        assertThat(trace.paths()).singleElement().satisfies(path -> {
            List<ProofHop> hops = path.hops();
            assertThat(hops).extracting(ProofHop::sourceId).containsExactly(M1, M2);
            assertThat(hops).extracting(ProofHop::targetId).containsExactly(M2, M3);
            assertThat(hops).extracting(ProofHop::reversed).containsExactly(false, true);
            assertThat(hops).extracting(ProofHop::confidence).containsExactly("EXACT", "INFERRED");
            assertThat(ReverseHopProofs.cited(trace, hops.get(1))).containsExactly(
                    new Cited(M3, LINK_FILE, 32, 32, "fixture", "INFERRED", "fixture"));
        });
    }

    @Test
    void aForwardHopAfterAReversedHopKeepsItsFactsWhileItsReferenceIdShifts() {
        ReverseHopProofs proofs = proofs();
        ProofTrace mixed = proofs.explain(N1, N3, "both", 2, 3);
        ProofTrace forwardAlone = proofs.explain(N2, N3, "forward", 1, 3);

        assertThat(mixed.paths()).singleElement().satisfies(path -> {
            List<ProofHop> hops = path.hops();
            assertThat(hops).extracting(ProofHop::reversed).containsExactly(true, false);
            assertThat(hops.get(0).targetId()).isEqualTo(hops.get(1).sourceId());
            assertThat(ReverseHopProofs.cited(mixed, hops.get(0))).containsExactly(
                    new Cited(N2, LINK_FILE, 41, 41, "fixture", "INFERRED", "fixture"));
            // FR-010 by content: the forward hop resolves to the very record it resolves to alone; only its id moved.
            assertThat(ReverseHopProofs.facts(mixed, hops.get(1)))
                    .isEqualTo(ReverseHopProofs.facts(forwardAlone, proofs.onlyHop(forwardAlone)));
            assertThat(hops.get(1).evidenceRefs()).containsExactly("ev-2");
        });
    }

    @Test
    void antiparallelTwinsOfOneTypeAreEachDescribedByTheLinkTheWalkCrossed() {
        ProofTrace trace = proofs().explain(Q1, Q2, "both", 1, 5);

        assertThat(trace.paths()).hasSize(2);
        List<ProofHop> hops = trace.paths().stream().map(path -> path.hops().getFirst()).toList();
        assertThat(hops).extracting(ProofHop::sourceId).containsOnly(Q1);
        assertThat(hops).extracting(ProofHop::targetId).containsOnly(Q2);
        assertThat(hops).extracting(hop -> hop.reversed() + "/" + hop.confidence() + "/"
                        + ReverseHopProofs.cited(trace, hop).getFirst().lineStart())
                .containsExactlyInAnyOrder("false/EXACT/51", "true/INFERRED/52");
    }

    @Test
    void aHopWhoseLinkCannotBeIdentifiedKeepsTheDefensiveShape() {
        GraphSnapshot snapshot = new GraphSnapshotStore().build("generation-1", "generation-1",
                endpoints(CALLER, CALLEE), List.of());
        RetrievalService.TraversePath legacy = new RetrievalService.TraversePath(List.of(CALLEE, CALLER),
                List.of("calls"), 1, 1.0);

        ProofTrace trace = new ExplainRelatedFormatter(new CannedService(legacy, snapshot), null)
                .formatTargetMode(new ExplainRelatedRequest(CALLEE, CALLER, "proof", 3, 1, "reverse"));

        ProofHop hop = trace.paths().getFirst().hops().getFirst();
        assertThat(hop).isEqualTo(new ProofHop(CALLEE, "calls", CALLER, "HEURISTIC", hop.edgeTypeDescription(),
                hop.edgeConfidenceClass(), hop.registryMiss(), List.of(), null, null, null, null, false));
        assertThat(trace.evidencePacket()).isEmpty();
    }

    @Test
    void crossedLinksThatAreNotParallelToTheLinkTypesFailFast() {
        GraphSnapshot snapshot = new GraphSnapshotStore().build("generation-1", "generation-1",
                ReverseHopWalkFixture.artifacts(), ReverseHopWalkFixture.links());
        RetrievalService.TraversePath broken = new RetrievalService.TraversePath(List.of(CALLER, CALLEE),
                List.of("calls"), 1, 1.0, List.of(), List.of(), null, null,
                List.of(stored(CALLER, "calls", CALLEE), stored(Q1, "calls", Q2)));

        assertThatThrownBy(() -> new ExplainRelatedFormatter(new CannedService(broken, snapshot), null)
                .formatTargetMode(new ExplainRelatedRequest(CALLER, CALLEE, "proof", 3, 1, "forward")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("crossedLinks");
    }

    @Test
    void aCrossedLinkThatDoesNotJoinTheHopsArtifactsFailsFast() {
        GraphSnapshot snapshot = new GraphSnapshotStore().build("generation-1", "generation-1",
                ReverseHopWalkFixture.artifacts(), ReverseHopWalkFixture.links());
        RetrievalService.TraversePath stray = new RetrievalService.TraversePath(List.of(CALLER, CALLEE),
                List.of("calls"), 1, 1.0, List.of(), List.of(), null, null, List.of(stored(Q1, "calls", Q2)));

        assertThatThrownBy(() -> new ExplainRelatedFormatter(new CannedService(stray, snapshot), null)
                .formatTargetMode(new ExplainRelatedRequest(CALLER, CALLEE, "proof", 3, 1, "forward")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("crossedLinks[0]");
    }

    @Test
    void aBothProofThatCrossesOnlyForwardLinksIsTheForwardProof() {
        ReverseHopProofs proofs = proofs();
        ProofTrace both = proofs.explain(P1, P3, "both", 2, 3);

        assertThat(both.paths()).isNotEmpty();
        assertThat(both.paths()).flatExtracting(ProofPath::hops).extracting(ProofHop::reversed).containsOnly(false);
        assertThat(both).isEqualTo(proofs.explain(P1, P3, "forward", 2, 3));
    }

    private static List<Artifact> endpoints(String... ids) {
        List<Artifact> all = ReverseHopWalkFixture.artifacts();
        return all.stream().filter(a -> List.of(ids).contains(a.id())).toList();
    }

    /** A service whose walk returns one canned path over a canned snapshot. */
    private static final class CannedService extends RetrievalService {
        private final RetrievalService.TraversePath path;
        private final GraphSnapshot snapshot;

        CannedService(RetrievalService.TraversePath path, GraphSnapshot snapshot) {
            this.path = path;
            this.snapshot = snapshot;
        }

        @Override
        public TraverseWithSnapshot traverseWithSnapshot(TraverseQuery query) {
            return new TraverseWithSnapshot(new TraverseResult("FRESH", List.of(path), false, List.of()), snapshot);
        }
    }
}
