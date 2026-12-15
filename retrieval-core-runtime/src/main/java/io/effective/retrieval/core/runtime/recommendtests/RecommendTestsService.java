package io.effective.retrieval.core.runtime.recommendtests;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.TestCoverageDiagnosticCodes;
import io.effective.retrieval.core.runtime.coverage.IndexStateSignal;
import io.effective.retrieval.core.runtime.coverage.TestCoverageReadModel;
import io.effective.retrieval.core.runtime.coverage.TestCoverageService;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 152 — the thin shared facade behind BOTH the {@code recommend_tests} MCP tool and the
 * {@code recommend-tests} CLI command (constitution V: one service, two surfaces — mirrors 086's
 * {@code FixContextService} / 151's {@code ValidateRefactoringService}). Resolves the active snapshot per call
 * via the SAME store the read tools use and delegates composition to the pure {@link RecommendTestsReadModel}.
 *
 * <p>Stateless. Never throws: an unbound project / missing/unreadable snapshot returns the
 * {@code recommend_tests.not_indexed} envelope; an empty/over-cap change-set returns the matching validation
 * envelope (decided by the read model). A resolvable snapshot with unknown/unsupported ids returns
 * {@code ok} with per-artifact gaps (never a wholesale reject, C-2).
 */
public final class RecommendTestsService {

    private final RecommendTestsReadModel readModel = new RecommendTestsReadModel();
    private final TestCoverageReadModel coverageReadModel = new TestCoverageReadModel();

    /**
     * Compose the bounded recommendation for {@code artifactIds} against the index at {@code projectRoot}.
     *
     * @param projectRoot     the active project root; {@code null} / missing snapshot → not-indexed envelope
     * @param artifactIds     the change-set ids (one or more of the v1 kinds)
     * @param includeExtended default TRUE; when false, the impact-radius tier / extendedTests is omitted
     * @param maxTestsPerTier per-tier output cap (≤0 → default 50)
     * @param graphStore      the injected snapshot store (same load path the read tools use)
     */
    public RecommendTestsResult recommend(Path projectRoot, List<String> artifactIds, boolean includeExtended,
                                          int maxTestsPerTier, GraphSnapshotStore graphStore) {
        return recommend(projectRoot, artifactIds, includeExtended, maxTestsPerTier, graphStore, null);
    }

    /**
     * Feature 259 lane (caveat) — overload that also surfaces the {@code test_coverage.recall_lower_bound}
     * caveat additively (FR-015): when a persisted recall-incompleteness signal is present, each change-set
     * subject with NO call-evidence coverage gets the SAME caveat {@code get_test_coverage} would emit (the
     * coverage read model is the single shared seam). {@code RecommendTestsResult.CAVEAT} stays byte-unchanged.
     */
    public RecommendTestsResult recommend(Path projectRoot, List<String> artifactIds, boolean includeExtended,
                                          int maxTestsPerTier, GraphSnapshotStore graphStore,
                                          IndexingManifestStore manifestStore) {
        GraphSnapshot snapshot = resolveSnapshot(projectRoot, graphStore);
        RecommendTestsResult result =
                readModel.materialize(snapshot, artifactIds, includeExtended, maxTestsPerTier);
        if (!result.ok() || snapshot == null) {
            return result;
        }
        var packed = pack(projectRoot,manifestStore,snapshot,result);
        if (!packed.ok()) return packed;
        var refs = io.effective.retrieval.core.runtime.coverage.TestReferenceEvidence.forRequest(
                projectRoot,manifestStore,snapshot,packed.changeSet());
        if (refs == null) return packed;
        var fitted = io.effective.retrieval.core.runtime.coverage.TestReferencePayload.fit(refs,
                RecommendationPayload.toPayload(packed),RecommendTestsReadModel.RESPONSE_SIZE_CEILING);
        return fitted == null ? packed : packed.withTestReferences(fitted);
    }

    private RecommendTestsResult pack(Path projectRoot, IndexingManifestStore manifestStore,
                                       GraphSnapshot snapshot, RecommendTestsResult result) {
        List<Diagnostic> signals = TestCoverageService.recallSignals(projectRoot, manifestStore);
        if (signals.isEmpty()) {
            return new RecommendationResponsePacker().pack(result);
        }
        // Feature 345 (T065, FR-024): the coverage delegation below now classifies boundness with the
        // SAME predicate the index-state surface uses, so a bound zero-artifact generation is not
        // silently reclassified as not-indexed halfway through this tool.
        //
        // T065's second half — carrying `index.coverage_violation` onto this result — is REFUTED, not
        // deferred. The only diagnostic carrier on RecommendTestsResult is `recallDiagnostics`, which is
        // feature 259's per-subject recall caveat and is rendered under that literal key on the MCP wire
        // (RecommendTestsTool.java:127). Publishing an index-coverage ERROR there would tell an agent
        // that test RECALL is incomplete, which is a different claim about a different subsystem — the
        // exact conflation T067 forbids one seam earlier. FR-025 binds the test-coverage surface, and
        // that surface carries the diagnostic (TestCoverageServiceCoverageDiagnosticTest).
        IndexStateSignal indexState = TestCoverageService.indexState(projectRoot, manifestStore);
        // Dedup by subject id so a subject appearing twice (e.g. method + declaring class) is not doubled.
        Map<String, Diagnostic> byTarget = new LinkedHashMap<>();
        for (String id : result.changeSet()) {
            for (Diagnostic diagnostic
                    : coverageReadModel.coverage(snapshot, id, signals, indexState).diagnostics()) {
                if (TestCoverageDiagnosticCodes.RECALL_LOWER_BOUND.equals(diagnostic.code())) {
                    byTarget.putIfAbsent(id, diagnostic);
                }
            }
        }
        return new RecommendationResponsePacker().pack(byTarget.isEmpty() ? result
                : result.withRecallDiagnostics(new ArrayList<>(byTarget.values())));
    }

    private static GraphSnapshot resolveSnapshot(Path projectRoot, GraphSnapshotStore graphStore) {
        if (projectRoot == null || graphStore == null) {
            return null;
        }
        Path snapshotPath = IndexingCoordinator.graphSnapshotPath(projectRoot);
        if (!Files.exists(snapshotPath)) {
            return null;
        }
        try {
            return graphStore.load(snapshotPath);
        } catch (RuntimeException ex) {
            return null;
        }
    }
}
