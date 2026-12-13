package io.effective.retrieval.core.runtime.review;

import io.effective.retrieval.core.api.model.review.ReviewControls;
import io.effective.retrieval.core.api.model.review.ReviewExecution;
import io.effective.retrieval.core.api.model.review.ReviewExecutor;
import io.effective.retrieval.core.api.model.review.ReviewExecutorConfig;
import io.effective.retrieval.core.api.model.review.ReviewFragment;
import io.effective.retrieval.core.api.model.review.ReviewPacket;
import io.effective.retrieval.core.api.model.review.ReviewTarget;
import io.effective.retrieval.core.api.model.review.TargetKind;
import io.effective.retrieval.core.runtime.coverage.TestCoverageReadModel;
import io.effective.retrieval.core.runtime.structure.ArtifactStructureService;
import io.effective.retrieval.core.runtime.structure.StructureProviderRegistry;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 218 (RC3.1): service-level wiring of the advisory {@code fragments} section — surfaced ONLY on the
 * advisory path, byte-identical to the list fed to the executor (FR-010), absent on the packet-only path
 * (US2), present-and-empty when nothing resolves (FR-012), and present-with-null-advisory when the executor
 * fails (the endpoint-down legality, critique C-3). The snapshot-only path has no projectRoot, so auto
 * anchors do not resolve; caller fragments drive the surfacing here. The selection/budget policy itself is
 * covered exhaustively by {@link ReviewFragmentSelectorTest}.
 */
class AdvisorySourceFragmentsTest {

    private AssembleReviewContextService service(ReviewExecutor executor, ReviewExecutorConfig config) {
        ReviewContextAssembler assembler = new ReviewContextAssembler(
                new ArtifactStructureService(new StructureProviderRegistry(List.of())),
                new TestCoverageReadModel(), new GraphTraversalService());
        return new AssembleReviewContextService(new TargetResolver(new ReviewTargetSearchStub()), assembler,
                executor, config);
    }

    private static ReviewExecutorConfig enabled() {
        return new ReviewExecutorConfig(true, "http://127.0.0.1:8182/", "m", 0.0, 60, List.of());
    }

    private static ReviewExecution advisory() {
        return new ReviewExecution(ReviewExecution.MODE_ADVISORY, "local", List.of());
    }

    private ReviewPacket run(AssembleReviewContextService svc, ReviewExecution execution,
                             List<ReviewFragment> callerFragments) {
        return svc.assembleFromSnapshot(ReviewFixtures.architectureGraph(), "code-reviewer",
                List.of(new ReviewTarget(ReviewFixtures.CLASS_IN_A, TargetKind.ARTIFACT_ID)),
                callerFragments, ReviewControls.defaults(), execution, null);
    }

    @Test
    void packetOnlyPathHasNoFragmentsSection() {
        ReviewPacket p = run(service(NoopReviewExecutor.INSTANCE, ReviewExecutorConfig.disabled()),
                ReviewExecution.defaults(), List.of());

        assertThat(p.fragments()).isNull();
        assertThat(ReviewPacketWire.toWire(p)).doesNotContainKey("fragments");
    }

    @Test
    void advisoryPathReturnsManifestWhileExecutorReceivesFullBodies() {
        // Feature 232: the RETURNED packet carries the slim manifest (fragments=null), but the executor STILL
        // receives the full-body list via its separate argument (FR-001/FR-008).
        List<List<ReviewFragment>> captured = new ArrayList<>();
        ReviewFragment caller = new ReviewFragment("caller-1", "source", "x.method:caller#m()", "a/F.java",
                "1-3", "java", "CALLER BODY");

        ReviewPacket p = run(service(StubReviewExecutor.capturingFragments(captured), enabled()),
                advisory(), List.of(caller));

        // The response carries the manifest, NOT the bodies.
        assertThat(p.fragments()).isNull();
        assertThat(p.fragmentManifest()).isNotNull();
        assertThat(p.fragmentManifest().entries()).singleElement().satisfies(e -> {
            assertThat(e.fragmentId()).isEqualTo("caller-1");
            assertThat(e.mapsTo()).isEqualTo("x.method:caller#m()");
            assertThat(e.byteCount()).isEqualTo("CALLER BODY".length());
        });
        assertThat(p.fragmentManifest().total()).isEqualTo(1);
        // The executor received the FULL body (with text), even though the response omitted it.
        assertThat(captured).singleElement().isEqualTo(List.of(caller));
        // Wire: distinct fragmentManifest key present, body-shaped fragments key absent.
        assertThat(ReviewPacketWire.toWire(p)).containsKey("fragmentManifest").doesNotContainKey("fragments");
    }

    @Test
    void advisoryWithNoProjectRootAndNoCallerYieldsPresentButEmptyManifest() {
        // assembleFromSnapshot has no projectRoot → auto anchors do not resolve; with no caller fragments the
        // manifest is present-and-empty (FR-012), distinguishable from the packet-only path's absence.
        ReviewPacket p = run(service(StubReviewExecutor.returning(), enabled()), advisory(), List.of());

        assertThat(p.fragments()).isNull();
        assertThat(p.fragmentManifest()).isNotNull();
        assertThat(p.fragmentManifest().entries()).isEmpty();
        assertThat(p.fragmentManifest().truncated()).isFalse();
        assertThat(p.fragmentManifest().omittedCount()).isEqualTo(0);
    }

    @Test
    void endpointFailureStillReturnsManifestWithNullAdvisory() {
        ReviewFragment caller = new ReviewFragment("caller-1", "source", "", "a/F.java", "1-1", "java", "B");

        ReviewPacket p = run(service(StubReviewExecutor.throwing(), enabled()), advisory(), List.of(caller));

        // Fragments are local — independent of the endpoint; a manifest-present/advisory-absent packet is legal.
        assertThat(p.advisory()).isNull();
        assertThat(p.fragments()).isNull();
        assertThat(p.fragmentManifest()).isNotNull();
        assertThat(p.fragmentManifest().entries()).singleElement()
                .satisfies(e -> assertThat(e.fragmentId()).isEqualTo("caller-1"));
    }
}
