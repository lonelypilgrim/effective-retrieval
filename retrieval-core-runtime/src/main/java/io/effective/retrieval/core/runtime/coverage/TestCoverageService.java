package io.effective.retrieval.core.runtime.coverage;

import static io.effective.retrieval.core.runtime.coverage.CoveragePageRead.direct;

import io.effective.retrieval.core.runtime.index.GenerationPublication;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.TestCoverageDiagnosticCodes;
import io.effective.retrieval.core.runtime.index.CoverageVerdictEvaluator;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/**
 * Feature 113 — the thin shared facade behind BOTH the {@code get_test_coverage} MCP tool and the
 * {@code test-coverage} CLI command (constitution V: one service, two surfaces — mirrors 111's
 * {@link io.effective.retrieval.core.runtime.architecture.ArchitectureOverviewService}). Resolves the active
 * snapshot per call via the SAME store the read tools use and delegates composition to the pure
 * {@link TestCoverageReadModel}.
 *
 * <p>Stateless. Never throws: an unbound project / missing/unreadable snapshot / unknown subject returns the
 * {@code test_coverage.not_indexed} envelope (FR-007/FR-012).
 */
public final class TestCoverageService {

    private final TestCoverageReadModel readModel = new TestCoverageReadModel();

    public CoveragePageRead page(Path root, String subject, GraphSnapshotStore graphs,
                                 IndexingManifestStore manifests, CoveragePageRequest request) {
        if (request.invalid()) return direct(CoveragePager.invalid());
        if (request.requestedRoot() != null && (root == null
                || !root.toAbsolutePath().normalize().equals(request.requestedRoot()))) {
            return direct(CoveragePager.unverified(request));
        }
        if (root == null || graphs == null || !Files.exists(IndexingCoordinator.graphSnapshotPath(root))) {
            return direct(request.cursor() == null ? readModel.coverage(null, subject) : CoveragePager.stale());
        }
        IndexingManifest manifest;
        GraphSnapshot snapshot;
        GenerationPublication.State state;
        String binding;
        try {
            var file = IndexingCoordinator.manifestPath(root);
            manifest = manifests == null ? null : manifests.load(file).orElse(null);
            if (manifest == null && !Files.notExists(file)) return direct(CoveragePager.unverified(request));
            state = GenerationPublication.inspect(root, manifest);
            snapshot = graphs.load(IndexingCoordinator.graphSnapshotPath(root));
            if (manifest == null) {
                if (GenerationPublication.hasReceipt(root)) return direct(CoveragePager.unverified(request));
                binding = null;
            } else {
                if (state.incomplete() || !manifest.generationId().equals(state.generation())
                        || !manifest.generationId().equals(snapshot.graphGenerationId())
                        || !manifest.generationId().equals(snapshot.artifactGenerationId())) {
                    return direct(CoveragePager.unverified(request));
                }
                binding = root.toRealPath().toString();
            }
        } catch (IOException | RuntimeException unavailable) {
            return direct(CoveragePager.unverified(request));
        }
        var view = readModel.page(snapshot, subject, recallSignals(root, manifests),
                indexState(root, manifests), binding, request);
        if (binding == null || !view.indexed()) return direct(view);
        if (request.cursor() == null && TestCoverageReadModel.KIND_JAVA_CLASS.equals(view.subjectKind())) {
            var refs = TestReferenceEvidence.forRequest(root, manifests, snapshot, List.of(subject));
            if (refs != null) view = view.withTestReferences(refs);
        }
        // CHECKING changes attempt and cache metadata without changing the serving publication.
        var after = GenerationPublication.inspect(root);
        if (after.incomplete() || !state.generation().equals(after.generation())
                || !java.util.Objects.equals(state.servingEpoch(), after.servingEpoch())) {
            return direct(CoveragePager.unverified(request));
        }
        if (state.degradedExtraction() || after.degradedExtraction()) return direct(view);
        return new CoveragePageRead(view, state.generation(), state.servingEpoch());
    }

    /**
     * Compose the bounded coverage view for {@code subjectId} against the index at {@code projectRoot}.
     *
     * @param projectRoot the active project root; {@code null} → not-indexed envelope
     * @param subjectId   the subject artifact id (test.junit.method / java.method / java.class)
     * @param graphStore  the injected snapshot store (same load path the read tools use)
     */
    public TestCoverageView coverage(Path projectRoot, String subjectId, GraphSnapshotStore graphStore) {
        return coverage(projectRoot, subjectId, graphStore, null);
    }

    /**
     * Feature 259 lane (caveat) — overload that also loads the persisted recall-incompleteness signal from
     * the indexing manifest (FR-018) so {@link TestCoverageReadModel} can append the
     * {@code test_coverage.recall_lower_bound} caveat. A null {@code manifestStore} (or an unreadable/absent
     * manifest) means NO signal → no caveat (false-alarm guard).
     */
    public TestCoverageView coverage(Path projectRoot, String subjectId, GraphSnapshotStore graphStore,
                                     IndexingManifestStore manifestStore) {
        if (projectRoot == null || graphStore == null) {
            return readModel.coverage(null, subjectId);
        }
        Path snapshotPath = IndexingCoordinator.graphSnapshotPath(projectRoot);
        if (!Files.exists(snapshotPath)) {
            return readModel.coverage(null, subjectId);
        }
        GraphSnapshot snapshot;
        try {
            snapshot = graphStore.load(snapshotPath);
        } catch (RuntimeException ex) {
            return readModel.coverage(null, subjectId);
        }
        var view = readModel.coverage(snapshot, subjectId, recallSignals(projectRoot, manifestStore),
                indexState(projectRoot, manifestStore));
        if (!TestCoverageView.STATUS_OK.equals(view.status())
                || !TestCoverageReadModel.KIND_JAVA_CLASS.equals(view.subjectKind())) return view;
        var refs = TestReferenceEvidence.forRequest(projectRoot,manifestStore,snapshot,List.of(subjectId));
        return refs == null ? view : view.withTestReferences(refs);
    }

    /**
     * Feature 345 (US4, FR-024/FR-025) — the index-state answer for the generation at
     * {@code projectRoot}, read from the SAME persisted manifest the index-state surface reads.
     *
     * <p>Research D22 said this needed "no new plumbing" and that claim is REFUTED twice over. First,
     * {@code TestCoverageDiagnosticCodes.isRecallIncompleteSignal} is a {@code .recall_incomplete}
     * suffix match that {@code index.coverage_violation} cannot satisfy, and the read model's
     * recall-signal parameter is a boolean latch, not a diagnostic carrier — routing the coverage ERROR
     * through it would raise feature 259's caveat instead of surfacing the code. Second, and decisively:
     * the four coverage diagnostics are NEVER written into {@link IndexingManifest#diagnostics()} (the
     * single-producer pin), so widening that filter would have matched nothing at all and shipped as
     * dead code that passed review. The diagnostics have to be PRODUCED here, from the persisted census,
     * by the one producer that is allowed to build them.
     *
     * <p>Fails closed, and the failure modes are distinct rather than collapsed into one:
     *
     * <ul>
     *   <li><b>no manifest scope</b> (a caller that passed no store) ⇒ {@link IndexStateSignal#UNKNOWN};
     *       the binding rule decides.</li>
     *   <li><b>an unreadable manifest</b> ⇒ {@code INCOMPATIBLE}. This is POSITIVE knowledge that the
     *       on-disk index cannot be read, so it overrides a snapshot that happens to load.</li>
     *   <li><b>an absent manifest</b> ⇒ {@link IndexStateSignal#UNKNOWN}, NOT {@code NOT_INDEXED}. This
     *       reads as an over-claim and it was one: a first draft returned {@code NOT_INDEXED} here, on
     *       the reasoning that {@code RetrievalService.status()} reports {@code NOT_INDEXED} for a
     *       manifest-less project and FR-024 demands agreement. {@code McpCliParityTest}'s
     *       snapshot-only wiring is the counter-example that killed it: a graph snapshot saved to disk
     *       with no manifest is a live, supported configuration whose coverage view has always been
     *       {@code ok} with real entries, and calling it not-indexed would have broken a shipped
     *       behaviour to enforce a rule about the opposite case. The manifest is ONE of the things that
     *       can be bound, not the definition of bound — so its absence is the absence of an ANSWER, and
     *       the binding rule supplies one.</li>
     * </ul>
     */
    public static IndexStateSignal indexState(Path projectRoot, IndexingManifestStore manifestStore) {
        if (projectRoot == null || manifestStore == null) {
            return IndexStateSignal.UNKNOWN;
        }
        Optional<IndexingManifest> manifest;
        try {
            manifest = manifestStore.load(IndexingCoordinator.manifestPath(projectRoot));
        } catch (RuntimeException ex) {
            return IndexStateSignal.of("INCOMPATIBLE");
        }
        if (manifest.isEmpty()) {
            return IndexStateSignal.UNKNOWN;
        }
        CoverageVerdictEvaluator.Verdict verdict = CoverageVerdictEvaluator.evaluate(manifest.get());
        // A non-demoted generation is left with a NULL aggregate rather than being labelled "FRESH".
        // The evaluator answers exactly one question — does coverage demote this generation — and the
        // manifest alone cannot tell FRESH from STALE or PARTIAL (that needs the Lucene generation
        // comparison RetrievalService does). All three are indexed, so the binding rule returns the same
        // answer without this seam asserting a freshness it did not establish.
        return new IndexStateSignal(
                verdict.demotesToInvalid() ? CoverageVerdictEvaluator.INVALID : null,
                verdict.diagnostics());
    }

    /**
     * Feature 259 lane (caveat) — the subset of persisted diagnostics that match the GENERIC
     * recall-incompleteness convention (no framework name; FR-018 / Principle I). Empty on any load failure.
     */
    public static List<Diagnostic> recallSignals(Path projectRoot, IndexingManifestStore manifestStore) {
        if (projectRoot == null || manifestStore == null) {
            return List.of();
        }
        try {
            Optional<IndexingManifest> manifest =
                    manifestStore.load(IndexingCoordinator.manifestPath(projectRoot));
            if (manifest.isEmpty()) {
                return List.of();
            }
            return manifest.get().diagnostics().stream()
                    .filter(d -> TestCoverageDiagnosticCodes.isRecallIncompleteSignal(d.code()))
                    .toList();
        } catch (RuntimeException ex) {
            return List.of();
        }
    }
}
