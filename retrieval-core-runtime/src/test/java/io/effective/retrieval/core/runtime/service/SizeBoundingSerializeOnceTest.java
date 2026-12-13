package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.shaping.ResponseEstimator;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Feature 196 (T014, FR-007 — OWNS L4 alone): the counting-serializer seam asserts the
 * size-bounding section's invocation discipline — EXACTLY ONE {@code serializedBytes} computation
 * on the not-oversized fast path (pre-196 code computed it 3×), per-iteration recompute of the
 * MUTATED list on the oversized path (a memo across iterations is FORBIDDEN — the list changes),
 * and exact served values on the empty-page and single-oversized-item boundaries.
 */
class SizeBoundingSerializeOnceTest {

    private static final String GENERATION_ID = "generation-196";

    private RetrievalService service;
    private final AtomicInteger serializations = new AtomicInteger();

    @BeforeEach
    void setUp() {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(List.of(
                artifact("java.class:com.example.AlphaOrderService", "AlphaOrderService"),
                artifact("java.class:com.example.BetaOrderService", "BetaOrderService"),
                artifact("java.class:com.example.GammaOrderService", "GammaOrderService")),
                GENERATION_ID);
        service = new RetrievalService(null, lucene, null, new GraphSnapshotStore(),
                new IndexingManifestStore(), Path.of("."));
        service.serializedBytesProbe = serializations::incrementAndGet;
    }

    private AgentNavigationResponse<RankedResult> search(int maxResults, int maxResponseSize) {
        RetrievalControls controls = new RetrievalControls(0.0, maxResults, maxResponseSize, 8, 8,
                200, true, Set.of(), Set.of());
        serializations.set(0);
        return service.searchArtifactsForAgent("OrderService", "java.class", null, controls, null);
    }

    @Test
    void notOversizedFastPathComputesSerializedBytesExactlyOnce() {
        AgentNavigationResponse<RankedResult> response = search(3, 32768);

        assertThat(response.data()).hasSize(3);
        assertThat(serializations.get())
                .as("not-oversized path must serialize for the bounding decision exactly once")
                .isEqualTo(1);
        assertThat(response.truncated()).isFalse();
        assertThat(response.responseSizeBytes())
                .isEqualTo(ResponseEstimator.searchBytes(response.data()));
        assertThat(response.pageInfo().total()).isEqualTo(3);
        assertThat(response.pageInfo().returned()).isEqualTo(3);
        assertThat(response.pageInfo().hasMore()).isFalse();
        assertThat(response.pageInfo().omittedCount()).isZero();
        assertThat(response.pageInfo().cursor()).isNull();
    }

    @Test
    void oversizedPathRecomputesTheMutatedListPerIterationAndConvergesToTheIdenticalPage() {
        // Probe the per-row size so the threshold keeps EXACTLY one row.
        AgentNavigationResponse<RankedResult> unbounded = search(3, 32768);
        int oneRowBytes = ResponseEstimator.searchBytes(unbounded.data().subList(0, 1));
        int twoRowBytes = ResponseEstimator.searchBytes(unbounded.data().subList(0, 2));
        assertThat(twoRowBytes).isGreaterThan(oneRowBytes);

        AgentNavigationResponse<RankedResult> response = search(3, oneRowBytes);

        // 3-row page over a 1-row budget: initial computation + one recompute per removal (2).
        assertThat(serializations.get())
                .as("oversized path = 1 initial + 1 recompute per remove-last iteration")
                .isEqualTo(3);
        assertThat(response.truncated()).isTrue();
        assertThat(response.data()).containsExactly(unbounded.data().get(0));
        assertThat(response.responseSizeBytes()).isEqualTo(oneRowBytes);
        assertThat(response.diagnostics()).contains("RESPONSE_TRUNCATED_AT_ITEM_BOUNDARY");
        assertThat(response.continuation()).isNotNull();
        assertThat(response.continuation().offset()).isEqualTo(1);
        assertThat(response.pageInfo().total()).isEqualTo(3);
        assertThat(response.pageInfo().returned()).isEqualTo(1);
        assertThat(response.pageInfo().hasMore()).isTrue();
        assertThat(response.pageInfo().omittedCount()).isEqualTo(2);
        assertThat(response.pageInfo().cursor()).isNotBlank();
    }

    @Test
    void emptyPageBoundaryComputesOnceAndServesTheEnvelopeBase() {
        RetrievalControls controls = new RetrievalControls(0.0, 3, 32768, 8, 8, 200, true,
                Set.of(), Set.of());
        serializations.set(0);
        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                "NoSuchThingAnywhere", "java.class", null, controls, null);

        // bounded is empty before the loop (safeOffset == ranked.size() == 0): single computation.
        assertThat(serializations.get()).isEqualTo(1);
        assertThat(response.truncated()).isFalse();
        assertThat(response.data()).isEmpty();
        assertThat(response.responseSizeBytes())
                .isEqualTo(ResponseEstimator.searchBytes(List.of()));
        assertThat(response.pageInfo().total()).isZero();
        assertThat(response.pageInfo().returned()).isZero();
    }

    @Test
    void singleOversizedItemBoundaryKeepsSkipSemanticsAndDiagnosticUnchanged() {
        AgentNavigationResponse<RankedResult> response = search(3, 60); // below ONE row's bytes

        // Every row removed: 1 initial + 3 recomputes.
        assertThat(serializations.get()).isEqualTo(4);
        assertThat(response.truncated()).isTrue();
        assertThat(response.data()).isEmpty();
        assertThat(response.responseSizeBytes())
                .isEqualTo(ResponseEstimator.searchBytes(List.of()));
        assertThat(response.diagnostics()).contains("RESPONSE_TRUNCATED_AT_ITEM_BOUNDARY");
        // skippedOversizedItem: the oversized head item is permanently SKIPPED (offset +1).
        assertThat(response.continuation()).isNotNull();
        assertThat(response.continuation().offset()).isEqualTo(1);
        assertThat(response.pageInfo().returned()).isZero();
        assertThat(response.pageInfo().total()).isEqualTo(3);
        assertThat(response.pageInfo().hasMore()).isTrue();
    }

    private static Artifact artifact(String id, String name) {
        Evidence evidence = new Evidence("test-fixture", "src/" + name + ".java", 1, 1, name,
                "fixture", Confidence.EXACT);
        return new Artifact(id, "java.class", "orders", name, "com.example." + name,
                "summary for " + name, name + " orders list", "src/" + name + ".java", Map.of(),
                "test-fixture", GENERATION_ID, List.of(evidence));
    }
}
