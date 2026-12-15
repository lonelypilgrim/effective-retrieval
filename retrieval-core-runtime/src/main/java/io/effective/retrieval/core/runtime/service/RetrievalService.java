package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactLookupResult;
import io.effective.retrieval.core.api.model.ChainDiagnosticCodes;
import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.cluster.ClusterPacket;
import io.effective.retrieval.core.api.model.structure.ArtifactStructure;
import io.effective.retrieval.core.runtime.cluster.ClusterForArtifactRequest;
import io.effective.retrieval.core.runtime.cluster.ClusterRetrievalService;
import io.effective.retrieval.core.runtime.cluster.ClusterStateLoader;
import io.effective.retrieval.cluster.core.ClusterStorageDiagnostics;
import io.effective.retrieval.core.runtime.cluster.ClusterStateLoader.LoadedCluster;
import io.effective.retrieval.core.runtime.cluster.DescribeClusterRequest;
import io.effective.retrieval.core.runtime.cluster.ListClustersRequest;
import io.effective.retrieval.core.runtime.structure.ArtifactStructureService;
import io.effective.retrieval.core.runtime.structure.StructureProviderRegistry;
import io.effective.retrieval.core.runtime.structure.StructureRequest;
import io.effective.retrieval.core.api.model.ContinuationMetadata;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.FlowDiagnosticCodes;
import io.effective.retrieval.core.api.model.FlowExplanationQuery;
import io.effective.retrieval.core.api.model.FlowExplanationResult;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.plugin.LexicalLinkTypes;
import io.effective.retrieval.core.api.plugin.LinkFieldProjection;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.IndexingValidationSummary;
import io.effective.retrieval.core.api.model.ResolutionQuery;
import io.effective.retrieval.core.api.model.ResolutionState;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.PageInfo;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.QueryFilters;
import io.effective.retrieval.core.api.model.QueryGuardBounds;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.ResponseConfidenceCalculator;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.shaping.ResponseEstimator;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import io.effective.retrieval.core.api.model.TestScope;
import io.effective.retrieval.core.api.plugin.ArtifactLookup;
import io.effective.retrieval.core.api.plugin.sdk.PathFilterMatcher;
import io.effective.retrieval.core.runtime.index.CoverageVerdictEvaluator;
import io.effective.retrieval.core.runtime.index.FileFactCache;
import io.effective.retrieval.core.runtime.index.IndexAttemptFailure;
import io.effective.retrieval.core.runtime.impact.diff.ProcessLauncher;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingException;
import io.effective.retrieval.core.runtime.index.SnapshotDiagnosticCodes;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.GenerationPublication;
import io.effective.retrieval.core.runtime.index.IndexWriterLock;
import io.effective.retrieval.core.runtime.index.StructuralPlausibilityRegistry;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.index.RuntimeIndexingSummaryBuilder;
import io.effective.retrieval.core.runtime.diagnostics.DiagnosticsService;
import io.effective.retrieval.core.runtime.workflow.RetrievalFailureDiagnosticService;
import io.effective.retrieval.core.runtime.service.search.AppendixPlacements;
import io.effective.retrieval.core.runtime.service.search.AppendixWindows;
import io.effective.retrieval.core.runtime.service.search.TieBreakRules;
import io.effective.retrieval.core.runtime.service.search.VerboseQueryGuard;
import io.effective.retrieval.graph.snapshot.GraphPath;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.graph.snapshot.ImpactTraversalResult;
import io.effective.retrieval.graph.snapshot.PathSearchResult;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import io.effective.retrieval.core.api.model.Link;

public class RetrievalService implements ArtifactLookup {
    // Feature 252 (FR-005): per-class JUL logger for index/load-path diagnostics. JUL defaults to
    // stderr (no ConsoleHandler/stdout sink added) so MCP stdio JSON-RPC framing is not corrupted (FR-009).
    private static final java.util.logging.Logger LOG =
            java.util.logging.Logger.getLogger(RetrievalService.class.getName());
    private static final IndexWriterLock WRITER_LOCK = new IndexWriterLock();

    private final List<Artifact> artifacts = new ArrayList<>();
    private final List<Diagnostic> diagnostics = new ArrayList<>();
    private String artifactGenerationId;
    /** Feature 442: the generation last SERVED (verified read or standalone load); the trace reads it lock-free. */
    private volatile String servedGenerationId;
    private String graphGenerationId;
    private String freshness = "NOT_INDEXED";
    /**
     * Feature 060 C1 fix: set by {@link #loadStoredIndex(Path)} when the on-disk
     * graph snapshot's {@code graphGenerationId} differs from the Lucene index's
     * generation. Read by {@link #status()} (to surface the {@code chain.generation_drift}
     * diagnostic + force PARTIAL freshness) and by {@code traverse} / {@code tracePath}
     * to permit best-effort read-through under PARTIAL-with-drift (per FR-005).
     * Cleared on every drift-free load and on every successful {@code indexProject}.
     *
     * <p>Idempotency interaction: if {@code loadStoredIndex} is called twice on the
     * same drifted index, the second call hits the existing Lucene-already-loaded
     * guard at line 181 and returns the cached state without re-evaluating. Drift
     * flag persists. To clear, the caller must run {@code indexProject} or load a
     * fresh, non-drifted snapshot from a different project root.
     */
    private boolean driftDetectedOnLoad = false;
    /** Companion of {@link #driftDetectedOnLoad}: the loaded snapshot's actual graph
     * generation id, captured during load. {@link #status()} reports this (instead of
     * the manifest generation) when {@code driftDetectedOnLoad} is set, so callers see
     * BOTH the Lucene and the divergent graph generations. */
    private String loadedGraphGenerationId = null;
    private final IndexingCoordinator indexingCoordinator;
    private final LuceneArtifactSearch artifactSearch;
    private final GraphTraversalService graphTraversal;
    // Feature 167 — the shared uncertainty composer for the impact-subset attachment (US2).
    private final io.effective.retrieval.core.runtime.uncertainty.UncertaintyReadModel uncertaintyReadModel =
            new io.effective.retrieval.core.runtime.uncertainty.UncertaintyReadModel();
    private final GraphSnapshotStore graphSnapshotStore;
    private final IncomingEvidence incomingEvidence = new IncomingEvidence();
    private final IndexingManifestStore manifestStore;
    private final Path projectRoot;
    // Feature 058: defaults to a provider-less (generic-fallback-only) composer;
    // RetrievalRuntimeFactory injects the ServiceLoader-backed registry via
    // withStructureService(...) so existing constructor call sites are unchanged.
    private ArtifactStructureService structureService =
            new ArtifactStructureService(new StructureProviderRegistry(List.of()));
    // Feature 059: stateless cluster-retrieval composer. The cluster snapshot is
    // loaded PER CALL (research R3) — not cached here.
    private ClusterRetrievalService clusterRetrievalService = new ClusterRetrievalService();
    // Feature 111: stateless architecture-overview composer (read-model v0). Resolves the active snapshot +
    // manifest (+ nullable cluster service) per call via the injected stores; never cached.
    private final io.effective.retrieval.core.runtime.architecture.ArchitectureOverviewService
            architectureOverviewService =
            new io.effective.retrieval.core.runtime.architecture.ArchitectureOverviewService();

    // Feature 113: the shared test→production coverage service (pure read model over the persisted graph).
    private final io.effective.retrieval.core.runtime.coverage.TestCoverageService
            testCoverageService = new io.effective.retrieval.core.runtime.coverage.TestCoverageService();

    // Feature 086: the shared assemble_fix_context service (pure read model over the persisted graph).
    private final io.effective.retrieval.core.runtime.fixcontext.FixContextService
            fixContextService = new io.effective.retrieval.core.runtime.fixcontext.FixContextService();

    // Feature 212 (RC1a): the shared assemble_review_context service. Constructed lazily so it captures the
    // ServiceLoader-backed structureService that withStructureService() injects post-construction.
    // Feature 443 (SVC-07): volatile for safe publication, like the read models below.
    private volatile io.effective.retrieval.core.runtime.review.AssembleReviewContextService reviewContextService;

    // Feature 166 (C-1): the profile loader used to thread the negative-constraints config onto the describe
    // surface, exactly as FixContextService does for assemble_fix_context.
    private final io.effective.retrieval.core.runtime.profile.ProjectProfileLoader negativeProfileLoader =
            new io.effective.retrieval.core.runtime.profile.ProjectProfileLoader();

    // Feature 151: the shared validate_refactoring service (pure read model over the persisted graph).
    private final io.effective.retrieval.core.runtime.validate.ValidateRefactoringService
            validateRefactoringService =
            new io.effective.retrieval.core.runtime.validate.ValidateRefactoringService();

    // Feature 152: the shared recommend_tests service (pure read model over the persisted graph).
    private final io.effective.retrieval.core.runtime.recommendtests.RecommendTestsService
            recommendTestsService =
            new io.effective.retrieval.core.runtime.recommendtests.RecommendTestsService();

    // Feature 191: the shared find_unreferenced service (pure negative-search read model over the
    // persisted graph) + the 178 edge-type registry it validates linkType / derives provenance from
    // (stored by withEdgeTypeRegistry — factory wiring).
    private final io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedService
            findUnreferencedService =
            new io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedService();
    // Feature 193: stack-trace ingester — shared MCP/CLI explain_stack_trace service (stateless).
    private final io.effective.retrieval.core.runtime.stacktrace.StackTraceExplainService
            stackTraceExplainService =
            new io.effective.retrieval.core.runtime.stacktrace.StackTraceExplainService();
    // Feature 236: structural-smell composer — shared MCP/CLI detect_smells service (stateless).
    private final io.effective.retrieval.core.runtime.claims.CheckFactsService checkFactsService =
            new io.effective.retrieval.core.runtime.claims.CheckFactsService();
    private final io.effective.retrieval.core.runtime.smells.GraphSmellService graphSmellService =
            new io.effective.retrieval.core.runtime.smells.GraphSmellService();
    private io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry edgeTypeRegistry;
    // Feature 501: the context-packet policy carrying the plugins' accepted declarations (factory wiring).
    private io.effective.retrieval.core.runtime.context.RelatedExpansionPolicy packetExpansionPolicy =
            new io.effective.retrieval.core.runtime.context.RelatedExpansionPolicy();
    // Feature 526: the link types the plugins declared and the registry accepted for the search appendix
    // (factory wiring). Empty outside the factory, which is the frozen scope exactly.
    private Set<String> appendixFollows = Set.of();
    // Feature 249 (FR-003, D3): the plugin-contributed entrypoint-kind registry, injected by
    // RetrievalRuntimeFactory and threaded into the EntrypointTraceReadModel ctor in traceFromEntrypoint.
    // Defaults to an EMPTY registry (honest "no entrypoint kinds") so non-factory construction paths and
    // tests degrade gracefully instead of NPE-ing.
    private io.effective.retrieval.core.runtime.trace.EntrypointKindRegistry entrypointKindRegistry =
            io.effective.retrieval.core.runtime.trace.EntrypointKindRegistry.empty();
    // Feature 337 (FR-001a): the plugin-declared structural-plausibility rules. EMPTY by default, which
    // means every generation evaluates clean — safe only because the owning plugin's declaration is
    // asserted directly by StructuralPlausibilityDeclarationTest (SC-007).
    private StructuralPlausibilityRegistry structuralPlausibilityRegistry =
            StructuralPlausibilityRegistry.empty();
    // Feature 204 (C1 fix): the declared artifact-kind vocabulary, injected by RetrievalRuntimeFactory
    // from the plugin descriptor list (the factory's SchemaRegistry never reaches this service). Used by
    // queryGraph to validate where={kind}. Null only for the bare new RetrievalService() facade default,
    // which has no bound snapshot and hits the not-indexed path before vocabulary validation runs.
    private Set<String> declaredArtifactKinds;

    // Feature 272 (T037): the structural-search collaborator (D2 decomposition). Built lazily on first
    // structuralSearch call from the injected StructuralAttributeRegistry + declaredArtifactKinds, so
    // RetrievalService stays a thin delegate. Null on the bare facade (no index) -> honest not-indexed.
    private io.effective.retrieval.core.runtime.schema.StructuralAttributeRegistry structuralAttributeRegistry;
    // Feature 443 (SVC-07): both are built lazily and published through a volatile; their getters read once.
    private volatile io.effective.retrieval.core.runtime.structural.StructuralSearchService structuralSearchService;
    private volatile io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolService resolveSymbolService;
    /** Feature 357: test-only resolve scan cap, per SERVICE INSTANCE (see withResolveCandidateScanCapForTest). */
    private int resolveCandidateScanCapForTest = Integer.MAX_VALUE;

    // Feature 123: node-visit budget for tracePath's bounded BFS. Defaults to the generous safety net;
    // contract tests inject a tiny value via withTraceNodeBudget to exercise the budget-exhausted branch
    // (the visited-set fix makes the 100k default unreachable on real graphs).
    private int traceNodeBudget = GraphTraversalService.DEFAULT_MAX_VISITED_NODES;

    /** Feature 310: the placement registry this service resolves strategy names against. */
    private final AppendixPlacements appendixPlacements;
    private final TieBreakRules tieBreakRules;
    /** Feature 364: the appendix-window registry this service resolves window names against. */
    private final AppendixWindows appendixWindows;

    // Feature 325 (ROADMAP #144, stage (b) first slice): the search_artifacts composer, extracted from
    // this class. Built lazily by agentSearchReadModel() so the four telescoping constructors stay
    // untouched (collapsing those is stage (c)). VOLATILE for safe PUBLICATION, not to prevent a
    // duplicate build — two composers would be harmless, an unpublished one would not. See
    // specs/325-retrieval-service-decomposition/evidence.md §8.
    private volatile AgentSearchReadModel agentSearchReadModel;

    /** Feature 326 — the traverse read model, cached like the composer above. See traverseReadModel(). */
    private volatile TraverseReadModel traverseReadModel;

    /**
     * Feature 327 — the impact read model, cached like its two siblings. The {@code volatile} carries
     * the same weight it does for {@code traverseReadModel}: without it a second thread could observe
     * a non-null reference to a partially constructed object.
     */
    private volatile ImpactReadModel impactReadModel;
    private volatile ProcessLauncher impactProcessLauncher; // null = ProcessLauncher.system(), resolved per call
    /** Feature 328 — lazily built like {@link #impactReadModel}; see {@link #storedIndexLoader()}. */
    private volatile StoredIndexLoader storedIndexLoader;
    /** Feature 329 — lazily built like the four above; see {@link #graphQueryReadModel()}. */
    private volatile GraphQueryReadModel graphQueryReadModel;

    public RetrievalService() {
        this(null, null, null, null, null, null);
    }

    public RetrievalService(
            IndexingCoordinator indexingCoordinator,
            LuceneArtifactSearch artifactSearch,
            GraphTraversalService graphTraversal,
            GraphSnapshotStore graphSnapshotStore,
            IndexingManifestStore manifestStore,
            Path projectRoot
    ) {
        this(indexingCoordinator, artifactSearch, graphTraversal, graphSnapshotStore, manifestStore,
                projectRoot, AppendixPlacements.shipped(), TieBreakRules.shipped(),
                AppendixWindows.shipped());
    }

    /**
     * Feature 310 (FR-016b/SC-009): the placement registry is INJECTABLE.
     *
     * <p>Without this the seam would be decoration: a strategy could be registered into a copy of the
     * registry and unit-tested, but could never govern a served order without editing production
     * code — which is exactly what SC-009 claims has not happened. Passing the registry in is what
     * makes "implementing the strategy alone is enough" true end-to-end.
     *
     * <p>Production uses {@link AppendixPlacements#shipped()} via the 6-arg constructor.
     */
    public RetrievalService(
            IndexingCoordinator indexingCoordinator,
            LuceneArtifactSearch artifactSearch,
            GraphTraversalService graphTraversal,
            GraphSnapshotStore graphSnapshotStore,
            IndexingManifestStore manifestStore,
            Path projectRoot,
            AppendixPlacements appendixPlacements
    ) {
        // Feature 311: back-compatible 7-arg overload (feature 310's placement-injecting signature) —
        // the tie-break registry defaults to the shipped one, so feature 310's suite keeps compiling
        // and behaving unchanged.
        this(indexingCoordinator, artifactSearch, graphTraversal, graphSnapshotStore, manifestStore,
                projectRoot, appendixPlacements, TieBreakRules.shipped(), AppendixWindows.shipped());
    }

    /**
     * Feature 311: the tie-break registry joins the placement registry as an injected dependency, for
     * the identical reason — a statically-resolved registry cannot be handed a test-only rule, so no
     * test could show that a registered rule governs a SERVED order rather than merely existing.
     */
    public RetrievalService(
            IndexingCoordinator indexingCoordinator,
            LuceneArtifactSearch artifactSearch,
            GraphTraversalService graphTraversal,
            GraphSnapshotStore graphSnapshotStore,
            IndexingManifestStore manifestStore,
            Path projectRoot,
            AppendixPlacements appendixPlacements,
            TieBreakRules tieBreakRules,
            AppendixWindows appendixWindows
    ) {
        this.indexingCoordinator = indexingCoordinator;
        this.artifactSearch = artifactSearch;
        this.graphTraversal = graphTraversal;
        this.graphSnapshotStore = graphSnapshotStore;
        this.manifestStore = manifestStore;
        this.projectRoot = projectRoot;
        this.appendixPlacements = appendixPlacements == null
                ? AppendixPlacements.shipped() : appendixPlacements;
        // Feature 311: injected for the same reason the placement registry is — a statically-resolved
        // registry cannot be given a test-only rule, so a test could never prove that a registered
        // rule governs a SERVED order rather than merely existing (310's first diff-gate finding).
        this.tieBreakRules = tieBreakRules == null ? TieBreakRules.shipped() : tieBreakRules;
        // Feature 364: injected for the third time, for the third instance of the same reason — a
        // statically-resolved registry cannot be handed a test-only window, so nothing could prove a
        // registered window governs a SERVED cut rather than merely existing.
        //
        // This WIDENS the existing injecting constructor rather than adding a fifth. The CONSTRUCTORS
        // pin has been frozen at 4 since feature 330, when a signature change turned out to be a
        // breaking change across 291 of 293 call sites. It is not one here: zero call sites outside
        // this class passed the pre-364 signature, so widening costs one test edit and no pin raise.
        this.appendixWindows = appendixWindows == null ? AppendixWindows.shipped() : appendixWindows;
    }


    /**
     * Feature 094 (FR-016/FR-013): exports the workspace at the given project root into a bundle.
     * Delegates to the coordinator (which holds the indexingInProgress lock), then returns a status.
     */
    public RetrievalStatus exportSnapshot(Path bundleTarget) {
        if (indexingCoordinator == null || projectRoot == null) {
            return new RetrievalStatus(null, null, "FAILED", List.of(
                    new io.effective.retrieval.core.api.model.Diagnostic(
                            "index.not_indexed", io.effective.retrieval.core.api.model.DiagnosticSeverity.ERROR,
                            "Export requires a wired retrieval service.",
                            List.of(), null, List.of(), "Wire the retrieval service correctly.",
                            "snapshot-export", "core-runtime")));
        }
        Path workspace = IndexingCoordinator.workspacePath(projectRoot);
        if (!Files.isDirectory(workspace)) {
            return indexingCoordinator.exportSnapshot(workspace, bundleTarget, null);
        }
        return withSnapshotWriter(SnapshotDiagnosticCodes.EXPORT_ERROR,
                owner -> indexingCoordinator.exportSnapshot(workspace, bundleTarget, resolveProfileHash(projectRoot), owner));
    }

    /**
     * Feature 094 (FR-016/FR-013): imports a bundle into the current project's workspace.
     * Delegates to the coordinator (which holds the indexingInProgress lock).
     * After a successful import, FORCES a reload past the idempotency guard at :250-258 (FR-013).
     *
     * <p>F-5 (inter-lock race fix): the forced Lucene reload and in-memory state reset are
     * passed as a {@code postImportAction} callback that runs INSIDE the coordinator's
     * {@code indexingInProgress} lock window, before the lock is released. This prevents a
     * concurrent {@code index()} from interleaving between the promote and the reload.
     */
    public RetrievalStatus importSnapshot(Path bundleSource, boolean overwrite) {
        if (indexingCoordinator == null || artifactSearch == null || projectRoot == null) {
            return new RetrievalStatus(null, null, "FAILED", List.of(
                    new io.effective.retrieval.core.api.model.Diagnostic(
                            "index.not_indexed", io.effective.retrieval.core.api.model.DiagnosticSeverity.ERROR,
                            "Import requires a wired retrieval service.",
                            List.of(), null, List.of(), "Wire the retrieval service correctly.",
                            "snapshot-import", "core-runtime")));
        }
        return withSnapshotWriter(SnapshotDiagnosticCodes.IMPORT_ERROR,
                owner -> importSnapshotOwned(projectRoot, bundleSource, overwrite, owner));
    }

    private RetrievalStatus withSnapshotWriter(String code, Function<IndexWriterLock.LockHandle, RetrievalStatus> action) {
        try {
            var lock = WRITER_LOCK.tryAcquire(projectRoot);
            if (lock.isEmpty()) {
                return IndexingCoordinator.writerBusyStatus();
            }
            try (var owner = lock.get()) {
                return action.apply(owner);
            }
        } catch (IndexingException failure) {
            LOG.log(java.util.logging.Level.WARNING, "Snapshot writer operation failed", failure);
            return new RetrievalStatus(null, null, "FAILED", List.of(new Diagnostic(code,
                    io.effective.retrieval.core.api.model.DiagnosticSeverity.ERROR,
                    "Snapshot writer operation failed.", List.of(), null, List.of(),
                    "Check workspace access and retry the snapshot operation.", "snapshot-diagnostic", "core-runtime")));
        }
    }

    private RetrievalStatus importSnapshotOwned(Path root, Path bundleSource, boolean overwrite,
                                                IndexWriterLock.LockHandle owner) {
        owner.requireRoot(root);
        String currentProfileHash = resolveProfileHash(root);
        Path workspace = IndexingCoordinator.workspacePath(root);

        // F-5: forced reload runs inside the coordinator's lock (postImportAction) so that no
        // concurrent index() can interleave between promote and the in-memory update.
        Runnable forcedReload = () -> {
            // FR-013: unconditionally reload Lucene past the idempotency guard
            adoptProfileTokenizationMode(workspace);
            artifactSearch.load(workspace);
            driftDetectedOnLoad = false;
            loadedGraphGenerationId = null;
        };

        RetrievalStatus importResult = indexingCoordinator.importSnapshot(bundleSource, workspace, overwrite,
                currentProfileHash, forcedReload, owner);

        if (!"FAILED".equals(importResult.freshness())) {
            // The Lucene reload already happened inside the lock; loadStoredIndex will see the
            // generation matches and skip reload (idempotency guard satisfied), then bind graph.
            RetrievalStatus bound = loadStoredIndex(root);
            List<io.effective.retrieval.core.api.model.Diagnostic> mergedDiags = new ArrayList<>(importResult.diagnostics());
            mergedDiags.addAll(bound.diagnostics());
            return new RetrievalStatus(bound.artifactGenerationId(), bound.graphGenerationId(),
                    bound.freshness(), mergedDiags, bound.validationSummary());
        }
        return importResult;
    }

    /**
     * Feature 094: accessor for the coordinator (for surface-level facade wiring).
     */
    public io.effective.retrieval.core.runtime.index.IndexingCoordinator coordinator() {
        return indexingCoordinator;
    }

    // package-private for unit testing (testability seam); not part of the public API
    String resolveProfileHash(Path root) {
        // Feature 251 (FR-001/FR-002/FR-003): return the real content-derived ProfileInputHash that the
        // last indexing run persisted in the fact-cache header (read header-only, fail-soft). When no
        // readable hash exists, return the honest "profile-unknown" sentinel — NEVER a directory-name
        // placeholder. The value is returned VERBATIM (FR-010); stale-cache semantics are intentional
        // (FR-008 — no live recompute on the read path).
        return FileFactCache.peekProfileInputHash(IndexingCoordinator.workspacePath(root))
                .filter(h -> !h.isBlank())
                .orElse("profile-unknown");
    }

    /**
     * Feature 094 (D-1): default bundle path relative to projectRoot. Committable, NOT gitignored
     * (the gitignore only covers {@code .effective-retrieval/}; the {@code *.jar} exclusion means we use
     * {@code .bundle} as the extension, not {@code .jar}).
     */
    public static final String DEFAULT_BUNDLE_RELATIVE_PATH = "retrieval-snapshot/graph-snapshot.v1.bundle";

    /**
     * Feature 094 (FR-007): explicit forced reindex — bypasses bundle import entirely, always runs
     * a full index, produces a new generationId.
     */
    public RetrievalStatus indexProjectForced(Path projectRoot) {
        return indexProject(projectRoot, true);
    }

    /**
     * Feature 094 (FR-006): bootstrap-before-incremental on the index/bind path.
     * Before running a full index, AND only when local freshness is NOT-FRESH (D-2), AND
     * a bundle exists at the default path AND verifies AND force is false → import and bind.
     * Read paths (loadStoredIndex, status) are NEVER modified (FR-019).
     */
    public RetrievalStatus indexProject(Path projectRoot) {
        return indexProject(projectRoot, false);
    }

    private RetrievalStatus indexProject(Path projectRoot, boolean force) {
        if (indexingCoordinator == null) {
            return indexInMemory();
        }
        try {
            var lock = WRITER_LOCK.tryAcquireForIndex(projectRoot);
            if (lock.isEmpty()) {
                return IndexingCoordinator.writerBusyStatus();
            }
            try (var owner = lock.get()) {
                return indexProjectOwned(projectRoot, force, owner);
            }
        } catch (IndexAttemptFailure failure) {
            return new RetrievalStatus(null, null, "FAILED", failure.diagnostics());
        }
    }

    /** Run indexing, including optional bootstrap, under the caller's live writer capability. */
    public RetrievalStatus indexProjectOwned(Path projectRoot, boolean force, IndexWriterLock.LockHandle owner) {
        owner.requireRoot(projectRoot);
        if (indexingCoordinator != null) {
            long started = System.nanoTime();
            IndexingManifest manifest;
            // Feature 502: the snapshot this run built (null when it built none), used once for the summary.
            GraphSnapshot builtSnapshot;
            try {
                if (GenerationPublication.snapshotRecoveryPending(projectRoot)) {
                    indexingCoordinator.recoverSnapshot(projectRoot, owner);
                }
                if (!force && GenerationPublication.inspect(projectRoot).allowsBootstrap()) {
                    RetrievalStatus bootstrapResult = tryBootstrapImport(projectRoot, owner);
                    if (bootstrapResult != null) {
                        return bootstrapResult;
                    }
                }
                IndexingCoordinator.IndexRun run = indexingCoordinator.indexRun(projectRoot, force, owner);
                manifest = run.manifest();
                builtSnapshot = run.snapshot();
            } catch (IndexAttemptFailure failure) {
                String prior = GenerationPublication.inspect(projectRoot).generation();
                return new RetrievalStatus(prior, prior, "FAILED", failure.diagnostics());
            }
            long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            if (manifest.diagnostics().stream().anyMatch(diagnostic -> "index.concurrent_call".equals(diagnostic.code()))) {
                return IndexingCoordinator.writerBusyStatus();
            }
            String state = manifest.diagnostics().stream().anyMatch(diagnostic ->
                    io.effective.retrieval.core.api.model.IndexDiagnosticCodes.SHRINK_REFUSED.equals(diagnostic.code()))
                    ? "FAILED" : manifest.diagnostics().stream()
                            .anyMatch(diagnostic -> io.effective.retrieval.core.api.model.IndexDiagnosticCodes.ARTIFACT_EXTRACTION_INCOMPLETE.equals(diagnostic.code()))
                                    ? "PARTIAL" : "FRESH";
            // Feature 060 C1 / T013b: clean re-index clears any prior drift state
            // captured by loadStoredIndex on a stale snapshot.
            if ("FRESH".equals(state)) {
                driftDetectedOnLoad = false;
                loadedGraphGenerationId = null;
            }
            IndexingValidationSummary summary =
                    validationSummary(projectRoot, manifest, state, elapsedMillis, builtSnapshot);
            // Feature 345 (T038 / D3): MCP action=reindex renders THIS object while action=inspect
            // renders the reloaded manifest. Joining only status() would ship the demotion on inspect
            // while reindex kept republishing FRESH for the same generation. Applied AFTER the summary
            // is built so a demotion does not also delete the validation summary.
            CoverageVerdictEvaluator.Verdict coverage = CoverageVerdictEvaluator.evaluate(manifest);
            List<Diagnostic> indexDiagnostics = new ArrayList<>(manifest.diagnostics());
            // Feature 533 (implementation-time correction): 337's verdict, as status() applies it, so the
            // index run reports the state the generation is then served at. Without it, index and MCP reindex
            // said FRESH for a generation that status() and inspect call PARTIAL, and the CLI gate missed it.
            if (!"FAILED".equals(state)) {
                Optional<Diagnostic> implausible = structuralPlausibilityRegistry.implausibilityDiagnostic(manifest);
                if (implausible.isPresent()) {
                    indexDiagnostics.add(implausible.get());
                    state = "PARTIAL";
                }
            }
            indexDiagnostics.addAll(coverage.diagnostics());
            return withCoverage(new RetrievalStatus(manifest.generationId(), manifest.generationId(),
                    CoverageVerdictEvaluator.aggregate(state, coverage), indexDiagnostics, summary),
                    coverage);
        }
        return indexInMemory();
    }

    private RetrievalStatus indexInMemory() {
        artifactGenerationId = "artifacts-1";
        graphGenerationId = "graph-1";
        freshness = "CURRENT";
        driftDetectedOnLoad = false;
        loadedGraphGenerationId = null;
        return status();
    }

    /**
     * Feature 094 (D-2 freshness gate): attempt bundle import BEFORE running a full index.
     * Returns a non-null {@link RetrievalStatus} when a bundle import succeeded or should
     * permanently short-circuit the full index; returns {@code null} to proceed with full index.
     *
     * <p>Conditions for import:
     * <ol>
     *   <li>Local workspace is NOT-FRESH (NOT_INDEXED or STALE or PARTIAL — not FRESH).</li>
     *   <li>A bundle exists at the default relative path.</li>
     *   <li>The shared import validates the bundle before publication.</li>
     * </ol>
     *
     * <p>This method is ONLY called from the index path (O-5). loadStoredIndex and status()
     * are never modified (FR-019).
     */
    private RetrievalStatus tryBootstrapImport(Path projectRoot, IndexWriterLock.LockHandle owner) {
        if (indexingCoordinator == null || artifactSearch == null) {
            return null;
        }
        // D-2: check local freshness — skip import if FRESH
        RetrievalStatus currentStatus = status();
        if ("FRESH".equals(currentStatus.freshness())) {
            return null; // already fresh, no import needed
        }
        // Resolve the default bundle path
        Path bundlePath = projectRoot.resolve(DEFAULT_BUNDLE_RELATIVE_PATH);
        if (!Files.exists(bundlePath)) {
            return null; // no bundle → fall through to full index
        }
        // Import the bundle (overwrite=true because we're bootstrapping into an empty/stale workspace)
        RetrievalStatus importResult = importSnapshotOwned(projectRoot, bundlePath, true, owner);
        if ("FAILED".equals(importResult.freshness()) && importResult.diagnostics().stream().noneMatch(d ->
                "snapshot.import_error".equals(d.code()) || "index.publication_incomplete".equals(d.code()))) {
            return null;
        }
        return importResult;
    }

    public <T> T readVerified(java.util.function.Supplier<T> operation) {
        Path root = projectRoot;
        // Directly wired services can combine an in-memory Lucene index with a graph fixture.
        // Runtime services and any workspace using a publication receipt must verify persisted reads.
        if (manifestStore == null || root == null || indexingCoordinator == null
                && !GenerationPublication.hasReceipt(root)) {
            return operation.get();
        }
        String[] verified = new String[1];
        T result = GenerationPublication.readVerified(root, state -> {
            verified[0] = state.generation();
            bindVerifiedGeneration(root, state);
        }, operation);
        // Feature 442 (FR-002a): committed only after the read returned normally; a nested read never binds.
        if (verified[0] != null) {
            servedGenerationId = verified[0];
        }
        return result;
    }

    /** Feature 442 (FR-001): a single volatile read -- no file, no lock, no supplier. */
    public String servedGenerationId() {
        return servedGenerationId;
    }

    private synchronized void bindVerifiedGeneration(Path root, GenerationPublication.State state) {
        if (state.generation() == null || artifactSearch == null || !GenerationPublication.hasReceipt(root)
                || artifactSearch.currentGenerationId().filter(state.generation()::equals).isPresent()) {
            return;
        }
        loadStoredIndex(root);
        if (artifactSearch.currentGenerationId().filter(state.generation()::equals).isEmpty()) {
            throw GenerationPublication.failure(state.generation(), "read", null);
        }
    }

    public RetrievalStatus status() {
        if (manifestStore != null && projectRoot != null) {
            Optional<IndexingManifest> manifest = manifestStore.load(IndexingCoordinator.manifestPath(projectRoot));
            var publication = GenerationPublication.inspect(projectRoot, manifest.orElse(null));
            if (publication.incomplete() && GenerationPublication.hasReceipt(projectRoot)) {
                return GenerationPublication.unavailable(projectRoot, publication);
            }
            if (manifest.isEmpty()) {
                // Feature 345 (T060, FR-022): an UNBOUND generation publishes the completeness key too,
                // as the literal UNKNOWN. NOT_INDEXED already says there is no generation; the
                // completeness axis must not contradict it with a number, and omitting the field reads
                // as "fine" rather than as "there is nothing to say".
                return withCoverage(new RetrievalStatus(null, null, "NOT_INDEXED", List.of()),
                        CoverageVerdictEvaluator.evaluate(null));
            }
            // Derive graphGenerationId from the manifest rather than loading the full snapshot.
            // This avoids deserializing potentially large graph snapshot files on every status poll.
            String manifestGeneration = manifest.get().generationId();
            String luceneGeneration = artifactSearch == null ? null : artifactSearch.currentGenerationId().orElse(null);
            // Check existence of the graph snapshot without loading it (file-system probe only).
            boolean graphSnapshotExists = Files.exists(IndexingCoordinator.graphSnapshotPath(projectRoot));
            List<Diagnostic> statusDiagnostics = new ArrayList<>();
            String state = publication.degradedExtraction() ? "PARTIAL" : "FRESH";
            if (publication.degradedExtraction()) {
                statusDiagnostics.addAll(manifest.get().diagnostics());
            } else {
                manifest.get().diagnostics().stream().filter(ClusterStorageDiagnostics::isStorageWarning)
                        .forEach(statusDiagnostics::add);
            }
            if (indexingCoordinator != null && !driftDetectedOnLoad && publication.incomplete()
                    || luceneGeneration == null || !luceneGeneration.equals(manifestGeneration) || !graphSnapshotExists) {
                state = "STALE";
                statusDiagnostics.add(diagnostic("retrieval.stale_generation", DiagnosticSeverity.WARN,
                        "Lucene and graph generations differ.", manifestGeneration));
            }
            // Feature 337 (FR-002): the structural-plausibility verdict. Added BEFORE the drift block so
            // a generation that is both drifted and implausible carries BOTH diagnostics (SC-009) —
            // neither cause may mask the other, and they are distinguished by code, not by freshness.
            Optional<Diagnostic> implausible =
                    structuralPlausibilityRegistry.implausibilityDiagnostic(manifest.get());
            if (implausible.isPresent()) {
                statusDiagnostics.add(implausible.get());
                state = "PARTIAL";
            }
            // Feature 345 (T038, FR-035/FR-039): the coverage verdict, overlaid HERE — above the drift
            // early return — for the same reason 337's verdict sits above it: a generation that is both
            // drifted and incomplete must carry BOTH reasons, and the drift branch RETURNS, so anything
            // applied below it would silently skip every drifted generation. The four coverage codes
            // reach the wire only through this overlay; they are never in manifest.diagnostics().
            CoverageVerdictEvaluator.Verdict coverage =
                    CoverageVerdictEvaluator.evaluate(manifest.get());
            statusDiagnostics.addAll(coverage.diagnostics());
            // Feature 060 C1 / T013a: incorporate the load-time drift flag. If
            // loadStoredIndex detected drift, override state to PARTIAL, surface
            // the chain.generation_drift diagnostic, and report the loaded snapshot's
            // generation id (not the manifest's). This makes drift observable on
            // every status() call until indexProject() clears the flag.
            if (driftDetectedOnLoad) {
                boolean alreadyHasDrift = statusDiagnostics.stream()
                        .anyMatch(d -> ChainDiagnosticCodes.GENERATION_DRIFT.equals(d.code()));
                if (!alreadyHasDrift) {
                    statusDiagnostics.add(new Diagnostic(ChainDiagnosticCodes.GENERATION_DRIFT,
                            DiagnosticSeverity.WARN,
                            "Loaded graph snapshot generation " + loadedGraphGenerationId
                                    + " differs from Lucene generation " + luceneGeneration + ".",
                            List.of(), null, List.of(),
                            "On-disk graph snapshot generation differs from the Lucene index generation; "
                                    + "re-index the project to recover.",
                            loadedGraphGenerationId, "core-runtime"));
                }
                state = "PARTIAL";
                return withCoverage(new RetrievalStatus(luceneGeneration, loadedGraphGenerationId,
                        CoverageVerdictEvaluator.aggregate(state, coverage), statusDiagnostics, null),
                        coverage);
            }
            // validationSummary is omitted from lightweight status polls (non-terminal/STALE).
            // It is only built during indexProject() after full indexing completes, or during
            // loadStoredIndex() binding when the index is known to be FRESH.
            return withCoverage(new RetrievalStatus(luceneGeneration, manifestGeneration,
                    CoverageVerdictEvaluator.aggregate(state, coverage), statusDiagnostics, null),
                    coverage);
        }
        // The non-manifest in-memory path: no persisted generation, so nothing backs a ratio — but the
        // key is still published (FR-022), for the same reason the NOT_INDEXED return publishes it.
        return withCoverage(
                new RetrievalStatus(artifactGenerationId, graphGenerationId, freshness, diagnostics),
                CoverageVerdictEvaluator.evaluate(null));
    }

    /**
     * Feature 345 (T060): attaches the completeness group and the bounded census summary to a status.
     *
     * <p>Every {@code status()} return and the post-index object go through here, including the two
     * returns that have no generation at all. They are NOT modelled on {@code validationSummary}, which
     * {@code status()} deliberately omits on routine polls because building it loads the graph
     * snapshot: these two are persisted scalars and bounded lists read from the manifest the poll
     * already loaded. Copying that omit onto them is the single change that would delete this feature
     * from the surface agents actually poll.
     */
    private static RetrievalStatus withCoverage(RetrievalStatus status,
            CoverageVerdictEvaluator.Verdict verdict) {
        return new RetrievalStatus(status.artifactGenerationId(), status.graphGenerationId(),
                status.freshness(), status.diagnostics(), status.state(), status.projectRoot(),
                status.jobId(), status.requestedAt(), status.startedAt(), status.completedAt(),
                status.queuePosition(), status.timeInStateSeconds(), status.validationSummary(),
                verdict.completeness(), verdict.censusSummary());
    }

    /**
     * Feature 351 (FR-012, serve-path leg): make the search instance adopt the tokenization mode the
     * project's profile selects, BEFORE the index is opened.
     *
     * <p>This is the join the feature was missing. {@code RetrievalRuntimeFactory.create} builds the
     * {@code LuceneArtifactSearch} and never configures it; the only production {@code configure}
     * calls live inside {@code IndexingCoordinator.commitToLucene}, so they run during an index RUN
     * and never on a process that merely serves. Every {@code load()} therefore validated the on-disk
     * stamp against the built-in default rather than against the profile, and an identifier-aware
     * index could not be opened by a restarted MCP server or by {@code er search} in a new shell.
     *
     * <p>Best-effort by design: a missing or malformed {@code retrieval-profile.yml} resolves to the
     * default mode and {@code load} then applies FR-012 exactly as before. Diagnostics are collected
     * and dropped here rather than surfaced, because this method's callers are already inside a
     * load/reload whose own diagnostics channel is the status object — a malformed profile is
     * reported by the paths that read it for their own purposes, and duplicating it on every reopen
     * would be noise.
     */
    private void adoptProfileTokenizationMode(Path workspace) {
        Path projectRoot = workspace == null ? null : workspace.getParent();
        if (projectRoot == null) {
            return;
        }
        List<io.effective.retrieval.core.api.model.Diagnostic> ignored = new ArrayList<>();
        var loaded = negativeProfileLoader.loadProfile(projectRoot, ignored);
        artifactSearch.applyServingTokenizationMode(
                new io.effective.retrieval.core.api.model.ProjectProfile(
                        projectRoot.getFileName() == null ? "project" : projectRoot.getFileName().toString(),
                        projectRoot, List.of(), List.of(), loaded.pluginSettings(), List.of(), Map.of(), null),
                d -> { });
    }

    public RetrievalStatus loadStoredIndex(Path projectRoot) {
        RetrievalStatus loaded = storedIndexLoader().loadStoredIndex(projectRoot);
        // Feature 442 (FR-002b): a STANDALONE successful load; inside a verified read only that read commits.
        if (loaded != null && !GenerationPublication.verifiedReadInFlight(projectRoot)
                && CoverageVerdictEvaluator.loadedSuccessfully(loaded.freshness())) {
            servedGenerationId = loaded.artifactGenerationId();
        }
        return loaded;
    }

    // package-private for unit testing (testability seam); not part of the public API
    IndexingValidationSummary validationSummary(
            Path projectRoot,
            IndexingManifest manifest,
            String state,
            long elapsedMillis
    ) {
        return validationSummary(projectRoot, manifest, state, elapsedMillis, null);
    }

    /**
     * Feature 502 (FR-001): {@code builtSnapshot} is the snapshot the run just built and saved; the summary
     * reads it instead of parsing the file back. When the run built none (NOOP, refusal) it is null and the
     * summary loads the file as before, with the 252 fallback.
     */
    IndexingValidationSummary validationSummary(Path projectRoot, IndexingManifest manifest, String state,
            long elapsedMillis, GraphSnapshot builtSnapshot) {
        if (!"FRESH".equals(state)) {
            return null;
        }
        Path snapshotPath = IndexingCoordinator.graphSnapshotPath(projectRoot);
        try {
            GraphSnapshot snapshot = builtSnapshot != null ? builtSnapshot : graphSnapshotStore.load(snapshotPath);
            return new RuntimeIndexingSummaryBuilder().build(manifest, snapshot, GenerationFreshnessState.CURRENT,
                    elapsedMillis, 100);
        } catch (RuntimeException ex) {
            // Feature 252 (site 1, FR-001a/FR-004): log the swallowed failure; the fallback (null) is
            // unchanged. Message carries the operation token + the throwing snapshot path.
            LOG.log(java.util.logging.Level.WARNING,
                    "runtime indexing summary failed on load path for " + snapshotPath
                            + "; returning null fallback", ex);
            return null;
        }
    }

    public RetrievalService withFreshness(String freshness) {
        this.freshness = freshness;
        return this;
    }

    public void addDiagnostic(Diagnostic diagnostic) {
        diagnostics.add(diagnostic);
    }

    public List<Diagnostic> diagnostics(DiagnosticSeverity minimumSeverity) {
        return new DiagnosticsService().aggregate(diagnostics, minimumSeverity);
    }

    public TracePathResult tracePath(String fromArtifactId, String toArtifactId) {
        return readVerified(() -> tracePathVerified(fromArtifactId, toArtifactId));
    }

    private TracePathResult tracePathVerified(String fromArtifactId, String toArtifactId) {
        // Bug F: blank IDs (e.g., when MCP clients send `from_artifact_id` per the
        // schema but the older wiring read `fromArtifactId` and defaulted to "")
        // used to fall through to GraphTraversal.findPath, which treated
        // startId.equals(targetId) as a valid self-loop and emitted a TraceHop
        // with all-empty fields. Reject blank IDs upfront with an actionable
        // diagnostic; agents see hops=[] (not [{empty}]) plus the cause.
        if (fromArtifactId == null || fromArtifactId.isBlank()
                || toArtifactId == null || toArtifactId.isBlank()) {
            String currentFreshness = isWired() ? status().freshness() : this.freshness;
            return new TracePathResult(currentFreshness, List.of(), List.of("trace.invalid_artifact_id"));
        }
        if (isWired()) {
            RetrievalStatus status = status();
            if ("NOT_INDEXED".equals(status.freshness())) {
                return new TracePathResult("NOT_INDEXED", List.of(), List.of(SearchDiagnosticCodes.NOT_INDEXED));
            }
            // Feature 060 C1 / T014: read-through under PARTIAL-with-drift.
            // Other PARTIAL causes (index.partial_index / index.incompatible_index)
            // still short-circuit because the snapshot may not be loadable.
            // Feature 345 (final-review I2): the SAME F1 defect TraverseReadModel:143 fixed, on the second
            // surface that carries this early return. An INVALID generation is current and merely
            // incomplete, so short-circuiting it to an empty hop list whose single stated reason is
            // retrieval.stale_generation is a false statement. Keyed on the DEMOTER set for the reason
            // spelled out at TraverseReadModel:139 (index.census_missing sits outside 337's
            // absence-unreliable set, so keying on that set would leave the FR-037 shape unfixed).
            boolean invalidDemoted = StructuralPlausibilityRegistry.demotesToInvalid(status.diagnostics());
            if (!"FRESH".equals(status.freshness()) && !driftDetectedOnLoad && !invalidDemoted) {
                return new TracePathResult(status.freshness(), List.of(), List.of("retrieval.stale_generation"));
            }
            // Feature 123: bounded BFS. A global visited set + node-visit budget replace the prior
            // unbounded findPath, so a hard/unreachable pair (row 066) no longer enumerates exponentially
            // and the MCP transport stays open. budgetExhausted is reported with its own diagnostic so an
            // aborted search is distinguishable from a genuine no-path (retrieval.no_path_found, unchanged).
            PathSearchResult search;
            try {
                search = graphTraversal.findPathWithin(
                        graphSnapshotStore.load(IndexingCoordinator.graphSnapshotPath(projectRoot)),
                        fromArtifactId, toArtifactId, 20, traceNodeBudget);
            } catch (RuntimeException ex) {
                // Feature 345 (final-review I2): scoped to the arm the line above newly ADMITS, exactly as
                // TraverseReadModel's catch is. Admitting an INVALID generation past a guard that used to
                // short-circuit it converts a coverage demotion into a THROW for the generation that also
                // lost its snapshot; every other path still propagates, unchanged.
                if (!invalidDemoted) {
                    throw ex;
                }
                // Built from the reasons ACTUALLY present, exactly as TraverseReadModel's catch is: a
                // demoter-only degrade that asserted retrieval.stale_generation would reinstate F1
                // inside the catch that was widened to remove it.
                return new TracePathResult(status.freshness(), List.of(),
                        losingDemoterCodes(status));
            }
            // Feature 345 (final-review I2): `invalidDemoted` belongs on BOTH of these, exactly as
            // TraverseReadModel:219-231 puts it on both. Admitting a demoted generation past the early
            // return without this would publish "FRESH" for a generation three other surfaces call
            // INVALID — trading one false statement (stale) for a worse one (fresh) — and would return an
            // empty hop list with no stated reason at all, which is the masking SC-009 exists to detect.
            // A generation that was READ THROUGH is reported at its own freshness; it was not certified.
            String readFreshness = driftDetectedOnLoad || invalidDemoted ? status.freshness() : "FRESH";
            List<String> readDiagnostics = new ArrayList<>();
            if (driftDetectedOnLoad) {
                readDiagnostics.add(ChainDiagnosticCodes.GENERATION_DRIFT);
            }
            readDiagnostics.addAll(losingDemoterCodes(status));
            readDiagnostics = List.copyOf(readDiagnostics);
            if (search.path().isEmpty()) {
                List<String> diagnostics = new ArrayList<>(readDiagnostics);
                diagnostics.add(search.budgetExhausted()
                        ? "trace.search_budget_exhausted" : "retrieval.no_path_found");
                return new TracePathResult(readFreshness, List.of(), List.copyOf(diagnostics));
            }
            GraphPath path = search.path().get();
            return new TracePathResult(readFreshness, List.of(path.artifactIds()), traceHops(path), readDiagnostics);
        }
        return new TracePathResult(freshness, List.of(), freshnessDiagnostics());
    }

    /**
     * Feature 345 (final review round 3, I3) — the demoter codes a READ result carries, staleness
     * included.
     *
     * <p>{@code INVALID} outranks {@code STALE} in FR-035's total order, so a generation that is both
     * publishes {@code INVALID} on the aggregate and the staleness survives only as its own diagnostic.
     * Carrying just the winner made the read surfaces disagree with {@code status()}, which keeps both.
     * Empty of staleness whenever no INVALID demoter fired, so the drift-only and healthy paths are
     * byte-identical to before.
     *
     * <p>The generation-id comparison is not belt-and-braces: {@code status()} emits
     * {@code retrieval.stale_generation} for an ABSENT SNAPSHOT as well as for a real mismatch, and on
     * the absent-snapshot degrade the ids agree. Carrying the claim there would say "Lucene and graph
     * generations differ" about generations that do not — the same false statement F1 removed. Mirrors
     * {@code TraverseReadModel.genuinelyStale} exactly; see the rationale there.
     */
    private static List<String> losingDemoterCodes(RetrievalStatus status) {
        List<String> codes = new ArrayList<>();
        List<String> demoters = StructuralPlausibilityRegistry.demoterCodesIn(status.diagnostics());
        boolean claimed = status.diagnostics() != null && status.diagnostics().stream()
                .anyMatch(d -> d != null && "retrieval.stale_generation".equals(d.code()));
        if (!demoters.isEmpty() && claimed && !java.util.Objects.equals(
                status.artifactGenerationId(), status.graphGenerationId())) {
            codes.add("retrieval.stale_generation");
        }
        codes.addAll(demoters);
        return List.copyOf(codes);
    }

    public ImpactResult impact(String artifactId) {
        return impact(new ImpactQuery(artifactId, RetrievalControls.defaults(), null));
    }

    public ImpactResult impact(ImpactQuery query) {
        return readVerified(() -> impactVerified(query));
    }

    private ImpactResult impactVerified(ImpactQuery query) {
        return impactReadModel().impact(query);
    }

    public FlowExplanationResult explainFlow(String artifactId) {
        return explainFlow(new FlowExplanationQuery(artifactId));
    }

    public FlowExplanationResult explainFlow(FlowExplanationQuery query) {
        return readVerified(() -> explainFlowVerified(query, false));
    }

    private FlowExplanationResult explainFlowVerified(FlowExplanationQuery query, boolean complete) {
        FlowExplanationQuery effectiveQuery = query == null ? new FlowExplanationQuery(null) : query;
        String entryId = originLabel(effectiveQuery.entryArtifactId());
        RetrievalStatus currentStatus = status();
        String generationId = currentStatus.artifactGenerationId() == null
                ? "not-indexed"
                : currentStatus.artifactGenerationId();
        if (effectiveQuery.entryArtifactId() == null || effectiveQuery.entryArtifactId().isBlank()) {
            return new FlowExplanationResult(entryId, generationId, impactFreshness(currentStatus),
                    "0 flow step(s)", List.of(), null,
                    List.of(flowDiagnostic(FlowDiagnosticCodes.INVALID_ENTRY_ID, DiagnosticSeverity.WARN,
                            "Flow explanation requires a non-blank entry artifact ID.",
                            List.of(), generationId, Map.of())));
        }
        if (!isWired() || "NOT_INDEXED".equals(currentStatus.freshness())) {
            return new FlowExplanationResult(entryId, "not-indexed", GenerationFreshnessState.NOT_INDEXED,
                    "0 flow step(s)", List.of(), null,
                    List.of(flowDiagnostic(FlowDiagnosticCodes.NOT_INDEXED, DiagnosticSeverity.WARN,
                            "Flow explanation requires an indexed project.",
                            List.of(entryId), generationId, Map.of())));
        }

        List<Diagnostic> flowDiagnostics = new ArrayList<>();
        GenerationFreshnessState freshnessState = impactFreshness(currentStatus);
        if (freshnessState == GenerationFreshnessState.STALE) {
            flowDiagnostics.add(diagnostic("retrieval.stale_generation", DiagnosticSeverity.WARN,
                    "Lucene and graph generations differ.", generationId));
        }

        GraphSnapshot snapshot;
        try {
            snapshot = graphSnapshotStore.load(IndexingCoordinator.graphSnapshotPath(projectRoot));
        } catch (RuntimeException ex) {
            return new FlowExplanationResult(entryId, generationId, GenerationFreshnessState.STALE,
                    "0 flow step(s)", List.of(), null,
                    List.of(flowDiagnostic(FlowDiagnosticCodes.GRAPH_UNAVAILABLE, DiagnosticSeverity.WARN,
                            "Graph snapshot is missing or unreadable.",
                            List.of(entryId), generationId, Map.of())));
        }
        if (snapshotIsStale(snapshot) && freshnessState != GenerationFreshnessState.STALE) {
            freshnessState = GenerationFreshnessState.STALE;
            flowDiagnostics.add(diagnostic("retrieval.stale_generation", DiagnosticSeverity.WARN,
                    "Lucene and loaded graph snapshot generations differ.", generationId));
        }
        DatabaseTableReferenceResolver.Resolution tableReference = resolveTableReference(entryId,
                effectiveQuery.controls().maxResults(), generationId);
        flowDiagnostics.addAll(tableReference.diagnostics());
        if (tableReference.ambiguous()) {
            return new FlowExplanationResult(entryId, generationId, freshnessState, "0 flow step(s)",
                    List.of(), null, flowDiagnostics);
        }
        entryId = tableReference.resolvedId();
        if (!artifactExists(snapshot, entryId)) {
            return new FlowExplanationResult(entryId, generationId, freshnessState, "0 flow step(s)",
                    List.of(), null,
                    List.of(flowDiagnostic(FlowDiagnosticCodes.ENTRY_NOT_FOUND, DiagnosticSeverity.WARN,
                            "Entry artifact not found: " + entryId,
                            List.of(entryId), generationId, Map.of("entryArtifactId", entryId))));
        }
        FlowExplanationQuery resolvedQuery = new FlowExplanationQuery(entryId, effectiveQuery.controls(),
                effectiveQuery.allowedArtifactKinds(), effectiveQuery.cursor());
        FlowExplanationEngine engine = new FlowExplanationEngine();
        return complete
                ? engine.explainComplete(resolvedQuery, snapshot, this::getArtifact, freshnessState, generationId,
                        flowDiagnostics)
                : engine.explain(resolvedQuery, snapshot, this::getArtifact, freshnessState, generationId,
                        flowDiagnostics);
    }

    /**
     * Feature 169 (Capability 1) — compose the bounded {@code trace_from_entrypoint} read-model: enumerate
     * candidates via {@link #resolve} by kind, rank by URL specificity, resolve handler links, run the
     * forward {@code calls}* walk of {@link #explainFlow}'s preflight (feature 524: the whole walk, never one flow
     * page) with {@code allowedLinkTypes = {calls}}
     * ONLY, harvest a rare direct {@code java.method}→{@code db.table} edge (else honest-empty +
     * {@code entrypoint.no_persistence_hop}), and terminate at method-level {@link #getTestCoverage}.
     * Never references the package-private {@code FlowExplanationEngine} from another module; never uses
     * {@code reversePaths}. Unbound/unindexed → an honest envelope with {@code entrypoint.not_indexed}.
     */
    public io.effective.retrieval.core.runtime.trace.EntrypointTraceResult traceFromEntrypoint(
            String entrypoint, String method, RetrievalControls controls, String cursor) {
        return traceFromEntrypoint(entrypoint, method, controls, cursor, null);
    }

    /**
     * Feature 524 (FR-004): as {@link #traceFromEntrypoint(String, String, RetrievalControls, String)}, with each
     * page's rows chosen so that {@code servedBytes} of the page fits {@code controls.maxResponseSize()}. The MCP
     * tool passes the UTF-8 length of the page's served JSON; {@code null} pages by row count alone (the CLI).
     */
    public io.effective.retrieval.core.runtime.trace.EntrypointTraceResult traceFromEntrypoint(
            String entrypoint, String method, RetrievalControls controls, String cursor,
            java.util.function.ToIntFunction<? super io.effective.retrieval.core.runtime.trace.EntrypointTraceResult>
                    servedBytes) {
        return readVerified(() -> traceFromEntrypointVerified(entrypoint, method, controls, cursor, servedBytes));
    }

    private io.effective.retrieval.core.runtime.trace.EntrypointTraceResult traceFromEntrypointVerified(
            String entrypoint, String method, RetrievalControls controls, String cursor,
            java.util.function.ToIntFunction<? super io.effective.retrieval.core.runtime.trace.EntrypointTraceResult>
                    servedBytes) {
        RetrievalControls effective = controls == null ? RetrievalControls.defaults() : controls;
        TraceContext context = loadTraceContext("entrypoint");
        if (context.snapshot() == null) {
            return new io.effective.retrieval.core.runtime.trace.EntrypointTraceResult(
                    context.notIndexedEnvelope(entrypoint, effective), List.of(), List.of(), List.of(),
                    List.of());
        }
        io.effective.retrieval.core.runtime.trace.FlowRunner flowRunner = (handlerId, maxDepth) -> {
            RetrievalControls flowControls = new RetrievalControls(effective.minScore(),
                    effective.maxResults(), effective.maxResponseSize(), effective.maxHops(), maxDepth,
                    effective.bm25MaxCandidates(), effective.includeLowConfidence(), Set.of("calls"),
                    Set.of());
            // Feature 524 (D1): the whole walk, unpaged; the trace pages it. Already inside readVerified.
            return explainFlowVerified(new FlowExplanationQuery(handlerId, flowControls, null), true);
        };
        io.effective.retrieval.core.runtime.trace.EntrypointTraceReadModel readModel =
                new io.effective.retrieval.core.runtime.trace.EntrypointTraceReadModel(context.snapshot(),
                        this::getArtifact, flowRunner, this::getTestCoverage, context.generationId(),
                        context.freshnessState(), entrypointKindRegistry);
        return readModel.compose(entrypoint, method, effective.maxDepth(), effective.maxResults(), cursor,
                servedBytes, effective.maxResponseSize());
    }

    /**
     * Feature 169 (Capability 2) — compose the bounded {@code trace_from_table} read-model: resolve the
     * canonical {@code db.table} id via {@link #resolveTableReference} (AMBIGUOUS → {@code table.ambiguous},
     * no silent root), run the {@code TableSectionWalker} (FORWARD {@code linksFrom} MyBatis section +
     * REVERSE fixed depth-2 {@code linksTo} JPA section), and terminate at BEST-EFFORT
     * {@link #getTestCoverage} per reached subject. Unbound/unindexed → honest envelope.
     */
    public io.effective.retrieval.core.runtime.trace.TableTraceResult traceFromTable(
            String tableName, RetrievalControls controls, String cursor) {
        return traceFromTable(tableName, controls, cursor, null);
    }

    /**
     * Feature 524 (FR-004): as {@link #traceFromTable(String, RetrievalControls, String)}, with each page's rows
     * chosen so that {@code servedBytes} of the page fits {@code controls.maxResponseSize()}; {@code null} pages by
     * row count alone.
     */
    public io.effective.retrieval.core.runtime.trace.TableTraceResult traceFromTable(
            String tableName, RetrievalControls controls, String cursor,
            java.util.function.ToIntFunction<? super io.effective.retrieval.core.runtime.trace.TableTraceResult>
                    servedBytes) {
        return readVerified(() -> traceFromTableVerified(tableName, controls, cursor, servedBytes));
    }

    private io.effective.retrieval.core.runtime.trace.TableTraceResult traceFromTableVerified(
            String tableName, RetrievalControls controls, String cursor,
            java.util.function.ToIntFunction<? super io.effective.retrieval.core.runtime.trace.TableTraceResult>
                    servedBytes) {
        RetrievalControls effective = controls == null ? RetrievalControls.defaults() : controls;
        TraceContext context = loadTraceContext("table");
        if (context.snapshot() == null) {
            return new io.effective.retrieval.core.runtime.trace.TableTraceResult(
                    context.notIndexedEnvelope(tableName, effective), List.of(), List.of(), List.of());
        }
        TableRoot root = resolveTableRoot(tableName, context.snapshot(), effective.maxResults(),
                context.generationId());
        io.effective.retrieval.core.runtime.trace.TableTraceReadModel readModel =
                new io.effective.retrieval.core.runtime.trace.TableTraceReadModel(context.snapshot(),
                        this::getArtifact, this::getTestCoverage, context.generationId(),
                        context.freshnessState());
        return readModel.compose(tableName, root.resolvedId(), root.ambiguous(),
                root.candidates(), effective.maxDepth(), effective.maxResults(), cursor, servedBytes,
                effective.maxResponseSize());
    }

    /**
     * Feature 169 (FR-011) — resolve a table name or id to the canonical {@code db.table} root. A
     * {@code db.table:} id goes through the legacy {@link #resolveTableReference} seam (AMBIGUOUS surfaces
     * the diagnostic, no silent pick). A plain table NAME enumerates {@code db.table} artifacts whose name
     * matches, deterministically sorted by id: a single survivor is canonical, more than one is AMBIGUOUS.
     */
    private TableRoot resolveTableRoot(String tableName, GraphSnapshot snapshot, int maxResults,
                                       String generationId) {
        if (tableName != null && tableName.trim().startsWith(DatabaseTableReferenceResolver.TABLE_KIND + ":")) {
            DatabaseTableReferenceResolver.Resolution resolution = resolveTableReference(tableName, maxResults,
                    generationId);
            return new TableRoot(resolution.resolvedId(), resolution.ambiguous(), resolution.candidates());
        }
        String needle = tableName == null ? "" : tableName.trim();
        List<String> matches = new ArrayList<>();
        for (Artifact artifact : snapshot.artifacts()) {
            if (!DatabaseTableReferenceResolver.TABLE_KIND.equals(artifact.kind())) {
                continue;
            }
            String name = artifact.name() == null ? "" : artifact.name();
            String qualified = artifact.qualifiedName() == null ? "" : artifact.qualifiedName();
            if (name.equalsIgnoreCase(needle) || qualified.equalsIgnoreCase(needle)
                    || artifact.id().equals(needle)) {
                matches.add(artifact.id());
            }
        }
        java.util.Collections.sort(matches);
        if (matches.isEmpty()) {
            return new TableRoot(needle, false, List.of());
        }
        if (matches.size() == 1) {
            return new TableRoot(matches.get(0), false, matches);
        }
        return new TableRoot(needle, true, matches);
    }

    private record TableRoot(String resolvedId, boolean ambiguous, List<String> candidates) {
    }

    /** Feature 169 — shared snapshot/generation/freshness loader for the two trace capabilities. */
    private TraceContext loadTraceContext(String codePrefix) {
        RetrievalStatus currentStatus = status();
        String generationId = currentStatus.artifactGenerationId() == null
                ? "not-indexed" : currentStatus.artifactGenerationId();
        if (!isWired() || "NOT_INDEXED".equals(currentStatus.freshness())) {
            return new TraceContext(null, generationId, GenerationFreshnessState.NOT_INDEXED, codePrefix);
        }
        GraphSnapshot snapshot;
        try {
            snapshot = graphSnapshotStore.load(IndexingCoordinator.graphSnapshotPath(projectRoot));
        } catch (RuntimeException ex) {
            return new TraceContext(null, generationId, GenerationFreshnessState.STALE, codePrefix);
        }
        GenerationFreshnessState freshnessState = impactFreshness(currentStatus);
        if (snapshotIsStale(snapshot) && freshnessState != GenerationFreshnessState.STALE) {
            freshnessState = GenerationFreshnessState.STALE;
        }
        return new TraceContext(snapshot, generationId, freshnessState, codePrefix);
    }

    private record TraceContext(GraphSnapshot snapshot, String generationId,
                                GenerationFreshnessState freshnessState, String codePrefix) {
        io.effective.retrieval.core.runtime.trace.TraceResponseEnvelope notIndexedEnvelope(String subject,
                RetrievalControls controls) {
            Diagnostic diagnostic = new Diagnostic(codePrefix + ".not_indexed", DiagnosticSeverity.WARN,
                    "Trace requires an indexed project.", List.of(), null, List.of(),
                    "Index the project before tracing.",
                    generationId == null || generationId.isBlank() ? "not-indexed" : generationId,
                    "core-runtime");
            return new io.effective.retrieval.core.runtime.trace.TraceResponseEnvelope(subject,
                    controls.maxDepth(), controls.maxResults(), null, false,
                    new io.effective.retrieval.core.runtime.trace.TraceResponseConfidence(null, null,
                            java.util.Map.of()),
                    GenerationFreshnessState.NOT_INDEXED, List.of(diagnostic), null);
        }
    }

    /**
     * Feature 383 (FR-004): give back everything this service is holding for its project, so the
     * MCP server's bound-project cache can evict it without leaking.
     *
     * <p><b>Why eviction is not enough on its own.</b> Dropping the last reference to a service
     * reclaims its heap — the collector takes the parsed graph snapshot and anything else on the
     * Java heap. It does not reclaim what {@link LuceneArtifactSearch} holds outside it: an open
     * {@code FSDirectory} and a cached {@code DirectoryReader}, whose segments Lucene 10 maps
     * through a shared {@code Arena} that is released on an explicit close and NOT when the owner
     * becomes unreachable. Bounding the cache without this method would swap the measured heap
     * exhaustion (41 server deaths in 1,159 binds) for a quieter descriptor and address-space leak.
     *
     * <p><b>Each step is independently guarded (C16).</b> By the time this runs the eviction is
     * already committed and the entry is gone from the cache, so there is no state to roll back to;
     * a failure releasing one resource must not strand the others. There is no ordering dependency
     * between the three, and no direction of failure that skips the rest.
     *
     * <p><b>Released, not poisoned (C15).</b> Callers of the facade look a service up and then use
     * it outside any lock, so one can still hold a reference across an eviction. Every step here
     * leaves its collaborator empty and usable rather than closed, so such a caller sees an empty
     * answer instead of an {@code AlreadyClosedException} surfacing on an unrelated call. This also
     * makes the method idempotent (C14) without counting.
     *
     * <p><b>On {@code artifacts}:</b> in production this list is always empty —
     * {@link #addArtifacts} has no production caller, only {@code tests/contract/*} — so clearing
     * it releases nothing on the bind path. It is cleared anyway because it costs nothing and keeps
     * the method correct if a caller ever appears; the two collaborators above are where the memory
     * actually is. Said here so nobody reads this line as evidence that the artifact list was part
     * of the leak.
     *
     * <p>Deliberately NOT {@code AutoCloseable}: that would imply a try-with-resources ownership
     * contract at construction sites which legitimately do not own this object's lifetime.
     */
    public void release() {
        servedGenerationId = null;
        incomingEvidence.clear();
        if (artifactSearch != null) {
            try {
                artifactSearch.close();
            } catch (RuntimeException ex) {
                LOG.log(java.util.logging.Level.FINE, "release: search close failed", ex);
            }
        }
        if (graphSnapshotStore != null) {
            try {
                graphSnapshotStore.invalidate();
            } catch (RuntimeException ex) {
                LOG.log(java.util.logging.Level.FINE, "release: snapshot invalidate failed", ex);
            }
        }
        try {
            artifacts.clear();
            diagnostics.clear();
        } catch (RuntimeException ex) {
            LOG.log(java.util.logging.Level.FINE, "release: collection clear failed", ex);
        }
    }

    /** Feature 472 (plan D4/D7): each id's stored literal content; in memory, the text Lucene stores. */
    Map<String, String> literalTexts(java.util.Collection<String> artifactIds) {
        if (artifactSearch != null) {
            return artifactSearch.literalTexts(artifactIds);
        }
        Set<String> wanted = artifactIds == null ? Set.of() : new java.util.HashSet<>(artifactIds);
        return artifacts.stream().filter(a -> wanted.contains(a.id())).collect(java.util.stream.Collectors.toMap(Artifact::id,
                a -> io.effective.retrieval.core.api.model.SearchLiteralFields.literalText(a.fields()), (a, b) -> a));
    }

    public void addArtifacts(List<Artifact> newArtifacts) {
        artifacts.addAll(newArtifacts);
    }

    public List<RankedResult> searchArtifacts(String query, String kindFilter, String moduleFilter, RetrievalControls controls) {
        return readVerified(() -> searchArtifactsVerified(query, kindFilter, moduleFilter, controls));
    }

    private List<RankedResult> searchArtifactsVerified(String query, String kindFilter, String moduleFilter, RetrievalControls controls) {
        RetrievalControls effective = controls == null ? RetrievalControls.defaults() : controls;
        return searchArtifactCandidates(query, kindFilter, moduleFilter, effective).stream()
                .limit(effective.maxResults())
                .toList();
    }

    private List<RankedResult> searchArtifactCandidates(
            String query,
            String kindFilter,
            String moduleFilter,
            RetrievalControls controls
    ) {
        if (artifactSearch != null) {
            return artifactSearch.searchCandidates(query, kindFilter, moduleFilter, controls);
        }
        String q = query == null ? "" : query.toLowerCase();
        RetrievalControls effective = controls == null ? RetrievalControls.defaults() : controls;
        // Feature 091a (I2): the legacy in-memory fallback honors the SAME structured filters as the
        // Lucene path, with the positional kindFilter merged into the kind set.
        QueryFilters filters = mergeKindFilter(kindFilter, effective.queryFilters());
        List<RankedResult> results = new ArrayList<>();
        for (Artifact artifact : artifacts) {
            if (!matchesFilters(artifact, filters)) {
                continue;
            }
            if (moduleFilter != null && !moduleFilter.equals(artifact.module())) {
                continue;
            }
            RankedResult result = match(artifact, q);
            if (result != null && result.score() >= effective.minScore()) {
                results.add(result);
            }
        }
        results.sort(Comparator.comparing((RankedResult r) -> phaseOrder(r.matchPhase()))
                .thenComparing(RankedResult::score, Comparator.reverseOrder())
                .thenComparing(RankedResult::artifactId));
        List<RankedResult> ranked = new ArrayList<>();
        for (int i = 0; i < results.size(); i++) {
            RankedResult result = results.get(i);
            // Feature 127: use withRank to preserve the new kind/module/moduleSource/location fields
            ranked.add(result.withRank(i + 1));
        }
        return ranked;
    }

    /** Feature 091a (I2): unions the positional kindFilter into the structured kind set (single path). */
    private static QueryFilters mergeKindFilter(String positionalKindFilter, QueryFilters filters) {
        QueryFilters base = filters == null ? QueryFilters.empty() : filters;
        if (positionalKindFilter == null || positionalKindFilter.isBlank()) {
            return base;
        }
        java.util.LinkedHashSet<String> kinds = new java.util.LinkedHashSet<>(base.kindFilter());
        kinds.add(positionalKindFilter.trim());
        return new QueryFilters(kinds, base.producerFilter(), base.requiredTokens(),
                base.prohibitedTokens(), base.testScope(), base.pathFilter());
    }

    /**
     * Feature 091a: the in-memory fallback equivalent of the Lucene filter clauses (exact for
     * kind/producer/scope; token presence for required/prohibited).
     *
     * <p><b>Fallback-only path.</b> This method is reachable ONLY when {@code artifactSearch == null}
     * (no Lucene index present). The production path is ALWAYS Lucene when an index exists, and uses
     * {@code StandardAnalyzer} term-equality over the {@code searchableText} field. This fallback
     * instead uses case-insensitive <b>SUBSTRING</b> matching ({@code text.contains(...)}), which is
     * intentionally LOOSER than the analyzer's token-equality: e.g. a {@code searchableText} of
     * {@code "category"} is matched by {@code requiredTokens=["cat"]} here, but NOT on the Lucene
     * path. Results from this fallback may therefore differ from the production Lucene path.
     *
     * <p><b>Feature 347:</b> java-source artifacts STORE their id as {@code searchableText} (the
     * flatten moved to Lucene write), so this matches on {@code SearchableText.indexed} — the same
     * text the index receives — rather than silently degrading to id-only matching.
     */
    private static boolean matchesFilters(Artifact artifact, QueryFilters filters) {
        if (!filters.kindFilter().isEmpty() && !filters.kindFilter().contains(artifact.kind())) {
            return false;
        }
        if (!filters.producerFilter().isEmpty() && !filters.producerFilter().contains(artifact.producer())) {
            return false;
        }
        String indexed = io.effective.retrieval.core.api.model.SearchableText.indexed(artifact);
        String text = indexed == null ? "" : indexed.toLowerCase();
        for (String token : filters.requiredTokens()) {
            if (!text.contains(token.toLowerCase())) {
                return false;
            }
        }
        for (String token : filters.prohibitedTokens()) {
            if (text.contains(token.toLowerCase())) {
                return false;
            }
        }
        if (filters.testScope() == TestScope.PROD && isTestSourceLocation(artifact.sourceLocation())) {
            return false;
        }
        if (filters.testScope() == TestScope.TEST && !isTestSourceLocation(artifact.sourceLocation())) {
            return false;
        }
        // Feature 091b (T019): pathFilter via AntPathMatcher over the :L-stripped sourceLocation.
        // OR-over-globs: at least one glob must match. Empty pathFilter = no-op (FR-010).
        if (!filters.pathFilter().isEmpty() && !pathFilterMatches(filters.pathFilter(), artifact.sourceLocation())) {
            return false;
        }
        return true;
    }

    /**
     * Feature 091b (T020, F-3): OR-over-globs match for a non-empty pathFilter over a
     * {@code :L}-stripped sourceLocation. Delegates to
     * {@link PathFilterMatcher#matches} — the single source of truth for
     * {@code :L}-strip + {@code AntPathMatcher} OR-match semantics shared by all three sites
     * (in-memory fallback, service-level legacy fast-path, and Lucene-level legacy path).
     */
    private static boolean pathFilterMatches(Set<String> pathFilter, String sourceLocation) {
        return PathFilterMatcher.matches(pathFilter, sourceLocation);
    }

    /** Delegates to {@link TestScopePredicate} — the ONE definition shared with the index side. */
    private static boolean isTestSourceLocation(String sourceLocation) {
        return io.effective.retrieval.core.api.model.TestScopePredicate.isTestSourceLocation(sourceLocation);
    }

    public AgentNavigationResponse<RankedResult> searchArtifactsForAgent(
            String query,
            String kindFilter,
            String moduleFilter,
            RetrievalControls controls
    ) {
        return searchArtifactsForAgent(query, kindFilter, moduleFilter, controls, null);
    }

    public AgentNavigationResponse<RankedResult> searchArtifactsForAgent(
            String query,
            String kindFilter,
            String moduleFilter,
            RetrievalControls controls,
            String cursor
    ) {
        return searchArtifactsForAgent(query, kindFilter, moduleFilter, controls, cursor, false);
    }

    /**
     * Feature 091a (C3): back-compatible 6-arg overload — {@code invalidMinConfidence}/{@code invalidPhase}
     * default to {@code false} (no invalid arg detected) so existing call sites compile and behave
     * unchanged.
     */
    public AgentNavigationResponse<RankedResult> searchArtifactsForAgent(
            String query,
            String kindFilter,
            String moduleFilter,
            RetrievalControls controls,
            String cursor,
            boolean invalidTestScope
    ) {
        return searchArtifactsForAgent(query, kindFilter, moduleFilter, controls, cursor, invalidTestScope,
                false, false);
    }

    /**
     * Feature 091a (C3): the canonical search-for-agent entry point. {@code invalidTestScope} is set by
     * the MCP/CLI parse boundary when the raw {@code testScope} value was unrecognized (the enum already
     * fell back to ANY); when true, the {@code search.invalid_test_scope} WARN code is merged onto the
     * non-legacy response diagnostics so the agent can see its filter was ignored.
     *
     * <p>Feature 289: {@code invalidMinConfidence}/{@code invalidPhase} mirror the same pattern — set by
     * the MCP/CLI parse boundary when the raw {@code minConfidence}/{@code phaseFilter} value carried an
     * unrecognized token (the effective {@link RetrievalControls} already fell back to no-floor / the
     * recognized-tokens-only exclude set); when true, {@code search.invalid_min_confidence} /
     * {@code search.invalid_phase} are merged onto the response diagnostics.
     */
    public AgentNavigationResponse<RankedResult> searchArtifactsForAgent(
            String query,
            String kindFilter,
            String moduleFilter,
            RetrievalControls controls,
            String cursor,
            boolean invalidTestScope,
            boolean invalidMinConfidence,
            boolean invalidPhase
    ) {
        return readVerified(() -> searchArtifactsForAgentVerified(query, kindFilter, moduleFilter, controls, cursor, invalidTestScope, invalidMinConfidence, invalidPhase));
    }

    private AgentNavigationResponse<RankedResult> searchArtifactsForAgentVerified(
            String query,
            String kindFilter,
            String moduleFilter,
            RetrievalControls controls,
            String cursor,
            boolean invalidTestScope,
            boolean invalidMinConfidence,
            boolean invalidPhase
    ) {
        // Feature 392 (ROADMAP #294, FR-001/FR-002): the caller-query HARD CEILING runs FIRST, here,
        // and nowhere else. First, because the only work permitted on a query above the ceiling is
        // counting its length -- ahead of the guard's blank check, the mode switch, the threshold test
        // and the cursor fingerprint, all of which read the text (an over-ceiling whitespace-only paste
        // reaches THIS branch, not the empty-query page; that difference is what pins the order). Here,
        // for the reason 384 gives below: this overload is the one point both surfaces cross, so a
        // ceiling sited in the MCP tool would leave `er search` unbounded and a ceiling sited in the
        // read model would sit behind a guard that has already scanned and reduced the text. Refuse,
        // never truncate: a shortened query is a wrong query (386). A null query has no length and
        // keeps the empty-query path it already had.
        int queryCodePoints = query == null ? 0 : query.codePointCount(0, query.length());
        if (queryCodePoints > QueryGuardBounds.CEILING) {
            // One count, one pass. The page's queryReduction is already null (no guard ran).
            return agentSearchReadModel().refuseOverCeiling(queryCodePoints)
                    .withTokenizationMode(artifactSearch == null ? null : artifactSearch.servedTokenizationMode());
        }
        // Feature 384 (ROADMAP #277, FR-002): the verbose-query guard runs HERE and NOWHERE ELSE.
        //
        // This overload is the single point the MCP tool and the CLI both cross — SearchArtifactsTool
        // reaches it through McpRetrievalFacade, RetrievalCliFacade reaches it directly, and the
        // three shorter overloads above delegate into it — so siting the guard here is what makes
        // Principle V ("MCP and CLI MUST return consistent results for equivalent requests") true by
        // construction rather than by two implementations agreeing. A guard in SearchArtifactsTool
        // would leave `er search` unguarded, and no pre-384 parity test would have noticed: every one
        // of them uses a query far below the threshold.
        //
        // It is also ABOVE the cursor fingerprint (AgentSearchReadModel takes it over the query it
        // receives), so every page of a paged search continues the same executed text without the
        // caller or the tool re-deriving the rewrite. And it is above Bm25SuppressionPolicy,
        // SubjectSeedResolver, refinementHints, the failure diagnostics and queryGrounding, so all of
        // them describe the query that actually ran, from one source of truth.
        VerboseQueryGuard.Outcome guarded = VerboseQueryGuard.apply(
                query, controls == null ? null : controls.queryMode());
        // Both surfaces get index tokenization here. A filter refusal has no executed query to report.
        AgentNavigationResponse<RankedResult> response = agentSearchReadModel().search(guarded.executedQuery(),
                        kindFilter, moduleFilter, controls, cursor, invalidTestScope, invalidMinConfidence, invalidPhase)
                .withTokenizationMode(artifactSearch == null ? null : artifactSearch.servedTokenizationMode());
        var reduction = guarded.reduction();
        return response.withQueryReduction(reduction != null
                && response.diagnostics().contains(SearchDiagnosticCodes.FILTER_TOO_COMPLEX) ? null : reduction);
    }

    /**
     * Feature 325 (ROADMAP #144, plan D3/D4a): the composer is built ONCE, lazily, in this factory and
     * never inline in the overload above. Wiring three collaborators plus an eleven-operation callback
     * seam is twenty-odd lines, and spending SC-002(a)'s 40-line budget on plumbing would fail that
     * criterion while the extraction itself succeeded — so the 8-arg method reads as a pure delegation.
     *
     * <p>Lazy rather than constructor-built for the same reason {@code reviewContextService} is: this
     * class has four telescoping constructors plus post-construction {@code with*} injectors, and
     * collapsing those is stage (c)'s job, not this slice's. Racing threads may build two composers;
     * the composer holds no mutable state of its own, so that is harmless.
     */
    private AgentSearchReadModel agentSearchReadModel() {
        AgentSearchReadModel local = agentSearchReadModel;
        if (local == null) {
            local = new AgentSearchReadModel(graphTraversal, appendixPlacements, tieBreakRules,
                    appendixWindows, new SearchCallbacks(), appendixFollows);
            agentSearchReadModel = local;
        }
        return local;
    }

    /**
     * Feature 325 — this service's side of {@link AgentSearchReadModel.ServiceCallbacks}. Every
     * operation delegates to the member that stayed behind, so the composer reaches the shared helpers
     * and the live mutable fields while depending only on the interface. Handing it {@code this}
     * instead would point the extracted type back at the god object and decouple nothing (plan D3).
     */
    private final class SearchCallbacks implements AgentSearchReadModel.ServiceCallbacks {

        @Override
        public QueryFilters mergeKindFilter(String positionalKindFilter, QueryFilters filters) {
            return RetrievalService.mergeKindFilter(positionalKindFilter, filters);
        }

        @Override
        public GraphSnapshot resolveActiveSnapshot() {
            return RetrievalService.this.resolveActiveSnapshot();
        }

        @Override
        public List<RankedResult> searchArtifactCandidates(String query, String kindFilter, String moduleFilter,
                RetrievalControls controls) {
            return RetrievalService.this.searchArtifactCandidates(query, kindFilter, moduleFilter, controls);
        }

        /** Feature 385: one search, read for both its rows and the bounds that shaped its query. */
        @Override
        public AgentSearchReadModel.BoundedCandidates searchArtifactCandidatesWithBounds(
                String query, String kindFilter, String moduleFilter, RetrievalControls controls) {
            if (artifactSearch == null) {
                return new AgentSearchReadModel.BoundedCandidates(
                        RetrievalService.this.searchArtifactCandidates(query, kindFilter, moduleFilter,
                                controls), List.of());
            }
            io.effective.retrieval.index.lucene.LuceneArtifactSearch.BoundedCandidates bounded =
                    artifactSearch.searchCandidatesWithBounds(query, kindFilter, moduleFilter, controls);
            return new AgentSearchReadModel.BoundedCandidates(bounded.results(), bounded.bounds(), bounded.bm25Tail());
        }

        @Override
        public Map<String, String> literalTexts(java.util.Collection<String> artifactIds) {
            return RetrievalService.this.literalTexts(artifactIds);
        }

        @Override
        public RetrievalStatus status() {
            return RetrievalService.this.status();
        }

        @Override
        public List<String> issuedQueryTokens(String query) {
            return artifactSearch == null ? List.of() : artifactSearch.issuedQueryTokens(query);
        }

        /**
         * Feature 369 (FR-005): exact-term identifier presence in the served index. Same shape as
         * {@link #issuedQueryTokens} above — an unwired facade answers {@code false}, which makes an
         * unwired search report the signal rather than throw, and the emit site's fire predicate is
         * what decides whether that reaches the wire.
         */
        @Override
        public boolean identifierPresent(String token) {
            return artifactSearch != null && artifactSearch.identifierPresent(token);
        }

        @Override
        public boolean sourceFilePresent(String name) {
            return artifactSearch != null && artifactSearch.sourceFilePresent(name);
        }

        @Override
        public io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolOutcome resolveSymbol(
                io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolRequest request) {
            return RetrievalService.this.resolveSymbolForSearch(request);
        }

        @Override
        public int serializedBytes(List<RankedResult> ranked) {
            return RetrievalService.this.serializedBytes(ranked);
        }

        @Override
        public Optional<AgentNavigationResponse<RankedResult>> legacyTableFastPath(String query, String kindFilter,
                String moduleFilter, RetrievalControls effective, String responseGeneration) {
            return RetrievalService.this.legacyTableFastPath(query, kindFilter, moduleFilter, effective,
                    responseGeneration);
        }

        @Override
        public String freshness() {
            // The RAW field, deliberately: it speaks the CURRENT/STALE/NOT_INDEXED vocabulary, which is
            // NOT the FRESH/... vocabulary status() reports. Both are read by the composed body.
            return RetrievalService.this.freshness;
        }

        @Override
        public String responseGeneration() {
            return RetrievalService.this.responseGeneration();
        }

        @Override
        public boolean indexUnusable() {
            return RetrievalService.this.isIndexUnusable();
        }

        @Override
        public Diagnostic diagnostic(String code, DiagnosticSeverity severity, String message, String generationId) {
            return RetrievalService.this.diagnostic(code, severity, message, generationId);
        }
    }

    /**
     * Feature 325: the generation id stamped on a search response — Lucene's current generation when
     * an index is wired, else the manifest-backed field. Lifted out of the extracted body because
     * {@code artifactGenerationId} is mutable, so the composer cannot capture it at construction.
     */
    private String responseGeneration() {
        return artifactSearch == null
                ? artifactGenerationId
                : artifactSearch.currentGenerationId().orElse(artifactGenerationId);
    }

    /**
     * Feature 091b (T020, D-1) — the legacy {@code db.table} id fast path, lifted out of
     * {@code searchArtifactsForAgent} verbatim by feature 325 and kept HERE rather than moved with the
     * rest of the body: it is the only in-span user of {@code DatabaseTableReferenceResolver.Resolution},
     * a package-private type of this package that {@code ...service.search} cannot name. A present
     * value IS the finished response; empty means fall through to the normal filtered search.
     *
     * <p>The pathFilter from controls is applied here via AntPathMatcher over the {@code :L}-stripped
     * sourceLocation. A non-match falls through. Empty pathFilter leaves the branch unchanged.
     */
    private Optional<AgentNavigationResponse<RankedResult>> legacyTableFastPath(
            String query,
            String kindFilter,
            String moduleFilter,
            RetrievalControls effective,
            String responseGeneration
    ) {
        DatabaseTableReferenceResolver.Resolution tableReference = resolveTableReference(query, effective.maxResults(),
                responseGeneration);
        if (!tableReference.legacy()) {
            return Optional.empty();
        }
        if (tableReference.ambiguous()) {
            return Optional.of(new AgentNavigationResponse<>(
                    responseGeneration == null ? "not-indexed" : responseGeneration,
                    List.of(), "0 ranked result(s)", tableReference.candidates(), false, 2, null,
                    tableReference.diagnostics().stream().map(Diagnostic::code).toList(),
                    ResponseConfidenceCalculator.fromRankedResults(List.of())));
        }
        if (tableReference.resolvedId().equals(tableReference.requestedId())) {
            return Optional.empty();
        }
        Optional<Artifact> artifact = getArtifact(tableReference.resolvedId());
        QueryFilters legacyFilters = effective.queryFilters() == null
                ? QueryFilters.empty() : effective.queryFilters();
        boolean pathFilterOk = legacyFilters.pathFilter().isEmpty() || (artifact.isPresent()
                && pathFilterMatches(legacyFilters.pathFilter(), artifact.get().sourceLocation()));
        if (artifact.isEmpty() || (kindFilter != null && !kindFilter.equals(artifact.get().kind()))
                || (moduleFilter != null && !moduleFilter.equals(artifact.get().module()))
                || !pathFilterOk) {
            return Optional.empty();
        }
        RankedResult result = result(artifact.get(), MatchPhase.EXACT, 1.0, List.of("legacyId"),
                "Legacy database table ID resolved to canonical qualified table ID");
        // Feature 091b (F-4): give the legacy fast-path a real PageInfo consistent with
        // FR-007 (total=1, returned=1, hasMore=false, omittedCount=0, cursor=null).
        int legacyByteEstimate = effective.detailLevel() != DetailLevel.FULL
                ? ResponseEstimator.conciseSearchBytes(List.of(result))
                : ResponseEstimator.searchBytes(List.of(result));
        PageInfo legacyPageInfo = new PageInfo(1, 1, false, 0, null,
                legacyByteEstimate, ResponseEstimator.tokens(legacyByteEstimate));
        return Optional.of(new AgentNavigationResponse<>(
                responseGeneration == null ? "not-indexed" : responseGeneration,
                List.of(result), "1 ranked result(s)", List.of(result.artifactId()), false,
                serializedBytes(List.of(result)), null,
                tableReference.diagnostics().stream().map(Diagnostic::code).toList(),
                ResponseConfidenceCalculator.fromRankedResults(List.of(result)),
                List.of(), legacyPageInfo));
    }


    public Optional<Artifact> getArtifact(String artifactId) {
        return readVerified(() -> getArtifactVerified(artifactId));
    }

    private Optional<Artifact> getArtifactVerified(String artifactId) {
        if (artifactSearch != null) {
            Optional<Artifact> exact = artifactSearch.getById(artifactId);
            if (exact.isPresent()) {
                return exact;
            }
            DatabaseTableReferenceResolver.Resolution tableReference = resolveTableReference(artifactId, 2,
                    artifactSearch.currentGenerationId().orElse(artifactGenerationId));
            if (tableReference.legacy() && !tableReference.ambiguous()
                    && !tableReference.resolvedId().equals(tableReference.requestedId())) {
                return artifactSearch.getById(tableReference.resolvedId());
            }
            return Optional.empty();
        }
        Optional<Artifact> exact = artifacts.stream().filter(artifact -> artifact.id().equals(artifactId)).findFirst();
        if (exact.isPresent()) {
            return exact;
        }
        DatabaseTableReferenceResolver.Resolution tableReference = resolveTableReference(artifactId, 2,
                artifactGenerationId);
        if (tableReference.legacy() && !tableReference.ambiguous()
                && !tableReference.resolvedId().equals(tableReference.requestedId())) {
            return artifacts.stream().filter(artifact -> artifact.id().equals(tableReference.resolvedId())).findFirst();
        }
        return Optional.empty();
    }

    /** Feature 058: inject the ServiceLoader-backed structure composer (factory wiring). */
    public RetrievalService withStructureService(ArtifactStructureService structureService) {
        if (structureService != null) {
            this.structureService = structureService;
        }
        return this;
    }

    /**
     * Feature 181: inject the 178 {@link io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry} into the
     * shared {@code FixContextService} (factory wiring; mirrors {@link #withStructureService}). This makes the
     * registry NON-NULL on every {@code risk}/{@code assemble} call path (CLI + MCP) so the loader's load-time
     * edge-type validation (FR-005) runs.
     */
    public RetrievalService withEdgeTypeRegistry(
            io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry edgeTypeRegistry) {
        fixContextService.withEdgeTypeRegistry(edgeTypeRegistry);
        // Feature 191: STORE the registry too — find_unreferenced validates linkType and derives
        // provenance owners from it (the 181 lesson: it was NOT otherwise threaded to this service).
        this.edgeTypeRegistry = edgeTypeRegistry;
        return this;
    }

    /**
     * Feature 249 (FR-003, D3): inject the plugin-contributed {@link
     * io.effective.retrieval.core.runtime.trace.EntrypointKindRegistry} (factory wiring; mirrors
     * {@link #withEdgeTypeRegistry}). {@code RetrievalRuntimeFactory} builds it once from the loaded
     * plugins' {@code entrypointKinds()} and hands it here so {@code traceFromEntrypoint} threads it into
     * the {@code EntrypointTraceReadModel} constructor. Null → keep the EMPTY default (no NPE).
     */
    public RetrievalService withEntrypointKindRegistry(
            io.effective.retrieval.core.runtime.trace.EntrypointKindRegistry entrypointKindRegistry) {
        this.entrypointKindRegistry = entrypointKindRegistry == null
                ? io.effective.retrieval.core.runtime.trace.EntrypointKindRegistry.empty()
                : entrypointKindRegistry;
        // Feature 268: forward to the fix-context service so the injected artifact.orphan exclusion in
        // assemble_fix_context's smellFindings section matches the production detect_smells path.
        fixContextService.withEntrypointKindRegistry(this.entrypointKindRegistry);
        return this;
    }

    /**
     * Feature 526: the factory's accepted appendix follows (package-private, like 501's wither). Null keeps the
     * frozen scope. Drops a read model built before the call so no search reads a stale scope.
     */
    RetrievalService withAppendixFollows(Set<String> follows) {
        this.appendixFollows = follows == null ? Set.of() : Set.copyOf(follows);
        this.agentSearchReadModel = null;
        return this;
    }

    /** Feature 501: the factory's packet policy (package-private, like the next wither). Null keeps the baseline. */
    RetrievalService withPacketExpansionPolicy(io.effective.retrieval.core.runtime.context.RelatedExpansionPolicy p) {
        this.packetExpansionPolicy = p == null ? new io.effective.retrieval.core.runtime.context.RelatedExpansionPolicy()
                : p;
        return this;
    }

    /**
     * Feature 337 (FR-001a): inject the plugin-contributed {@link StructuralPlausibilityRegistry}
     * (factory wiring; mirrors {@link #withEntrypointKindRegistry}). {@code RetrievalRuntimeFactory}
     * builds it once from the loaded plugins' {@code structuralPlausibilityRules()}. Null → keep the
     * EMPTY default (no NPE), which reports every generation clean.
     *
     * <p>Package-private, unlike its {@code withEntrypointKindRegistry} sibling: the only caller is
     * {@code RetrievalRuntimeFactory}, which lives in this package, so a public modifier would widen the
     * facade's API surface (and its PUBLIC_METHODS pin) for nothing.
     */
    RetrievalService withStructuralPlausibilityRegistry(StructuralPlausibilityRegistry registry) {
        this.structuralPlausibilityRegistry =
                registry == null ? StructuralPlausibilityRegistry.empty() : registry;
        return this;
    }

    /**
     * Feature 204 (C1 fix): inject the declared artifact-kind vocabulary (factory wiring; mirrors
     * {@link #withEdgeTypeRegistry}). {@code RetrievalRuntimeFactory.create} computes the set from the
     * plugin descriptor list and hands it here so {@code queryGraph} can validate {@code where={kind}}
     * against DECLARED kinds (a declared-but-absent kind is an honest zero, NOT a rejection — FR-007).
     */
    public RetrievalService withDeclaredArtifactKinds(Set<String> declaredArtifactKinds) {
        this.declaredArtifactKinds = declaredArtifactKinds == null
                ? null : Set.copyOf(declaredArtifactKinds);
        return this;
    }

    /**
     * Feature 272 (T037): inject the structural-attribute registry (factory wiring; mirrors
     * {@link #withDeclaredArtifactKinds}). {@code RetrievalRuntimeFactory} builds it once from the
     * loaded plugins' {@code structuralAttributes()}; this service hands it (plus the declared-kind
     * universe) to the {@code StructuralSearchService} so {@code structuralSearch} validates + compiles
     * + ranks through one collaborator. Null keeps {@code structuralSearch} on the honest not-indexed
     * path (no NPE).
     */
    public RetrievalService withStructuralAttributeRegistry(
            io.effective.retrieval.core.runtime.schema.StructuralAttributeRegistry structuralAttributeRegistry) {
        this.structuralAttributeRegistry = structuralAttributeRegistry;
        this.structuralSearchService = null; // rebuild lazily; factory-only, not atomic vs a concurrent build
        return this;
    }

    /**
     * Feature 272 (T037) — the THIN delegate: validate -> compile -> execute -> rank -> disclose ->
     * paginate via {@link io.effective.retrieval.core.runtime.structural.StructuralSearchService},
     * returning the standard {@code AgentNavigationResponse<RankedResult>} envelope (the
     * {@code matchedAttributes} disclosure rides the {@link #structuralSearchOutcome} sidecar). Honest
     * freshness on zero-match/not-indexed/stale (RC-004).
     */
    public AgentNavigationResponse<RankedResult> structuralSearch(
            io.effective.retrieval.core.api.model.structural.StructuralSearchRequest request) {
        return structuralSearchOutcome(request).response();
    }

    /**
     * Feature 272 (T037) — the full structural-search outcome: the bounded ranked envelope PLUS the
     * per-result {@code matchedAttributes} sidecar (FR-024), keyed by artifact id. The MCP/CLI surface
     * (Increment 3) and the engine tests read this; {@link #structuralSearch} returns only the envelope.
     */
    public io.effective.retrieval.core.api.model.structural.StructuralSearchOutcome structuralSearchOutcome(
            io.effective.retrieval.core.api.model.structural.StructuralSearchRequest request) {
        return readVerified(() -> structuralSearchOutcomeVerified(request));
    }

    private io.effective.retrieval.core.api.model.structural.StructuralSearchOutcome structuralSearchOutcomeVerified(
            io.effective.retrieval.core.api.model.structural.StructuralSearchRequest request) {
        java.util.Objects.requireNonNull(request, "request");
        io.effective.retrieval.core.runtime.structural.StructuralSearchService service = structuralSearchService();
        RetrievalStatus currentStatus = status();
        String generationId = currentStatus.artifactGenerationId();
        GenerationFreshnessState freshness = impactFreshness(currentStatus);
        return service.search(request, generationId, freshness);
    }

    private io.effective.retrieval.core.runtime.structural.StructuralSearchService structuralSearchService() {
        io.effective.retrieval.core.runtime.structural.StructuralSearchService local = structuralSearchService;
        if (local == null) {
            Set<String> kinds = declaredArtifactKinds == null ? Set.of() : declaredArtifactKinds;
            local = new io.effective.retrieval.core.runtime.structural.StructuralSearchService(
                    artifactSearch, structuralAttributeRegistry, kinds);
            structuralSearchService = local;
        }
        return local;
    }

    /**
     * Feature 292 — resolve a symbol name to a unique artifact id or an honest candidate set. Shared
     * service path for MCP {@code resolve_symbol} and CLI {@code resolve}.
     */
    public io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolOutcome resolveSymbol(
            io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolRequest request) {
        return readVerified(() -> resolveSymbolVerified(request, true));
    }

    /**
     * Feature 515 (FR-008) — the resolve that search's name arm and subject seeder consult: {@link #resolveSymbol}
     * without the token near-miss read, since search reads only the variant and diagnostics.
     */
    protected io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolOutcome resolveSymbolForSearch(
            io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolRequest request) {
        return readVerified(() -> resolveSymbolVerified(request, false));
    }

    private io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolOutcome resolveSymbolVerified(
            io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolRequest request, boolean tokens) {
        io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolService service = resolveSymbolService();
        RetrievalStatus currentStatus = status();
        String generationId = currentStatus.artifactGenerationId();
        if ((generationId == null || generationId.isBlank()) && artifactSearch != null) {
            generationId = artifactSearch.currentGenerationId().orElse(generationId);
        }
        GenerationFreshnessState freshness = impactFreshness(currentStatus);
        return service.resolve(request, generationId, freshness, tokens);
    }

    private io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolService resolveSymbolService() {
        io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolService local = resolveSymbolService;
        if (local == null) {
            local = new io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolService(artifactSearch);
            if (resolveCandidateScanCapForTest != Integer.MAX_VALUE) {
                local.setCandidateScanCapForTests(resolveCandidateScanCapForTest); // before publication
            }
            resolveSymbolService = local;
        }
        return local;
    }

    /**
     * Feature 357 (FR-007b, test-only): lowers the resolve post-order candidate scan cap on THIS
     * service's own {@code ResolveSymbolService}.
     *
     * <p>A {@code with*} injection seam rather than a constructor parameter because this class's
     * constructor arity is frozen and pinned since feature 330. Package-private and non-static: the
     * cap used to be a {@code static volatile} on {@code ResolveSymbolService}, and a deterministic
     * reproduction showed one test class lowering it to 5 while an unrelated class expecting 40
     * candidates read the poisoned value under class-level parallelism. Per-instance, two concurrent
     * tests hold two independent services and neither can see the other's cap.
     */
    RetrievalService withResolveCandidateScanCapForTest(int cap) {
        this.resolveCandidateScanCapForTest = cap;
        io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolService local = resolveSymbolService;
        if (local != null) {
            local.setCandidateScanCapForTests(cap);
        }
        return this;
    }

    /** Feature 059: inject the cluster-retrieval composer (factory wiring). */
    public RetrievalService withClusterRetrievalService(ClusterRetrievalService clusterRetrievalService) {
        if (clusterRetrievalService != null) {
            this.clusterRetrievalService = clusterRetrievalService;
        }
        return this;
    }

    /**
     * Feature 123: inject the {@code trace_path} node-visit budget. Production keeps the generous default
     * ({@link GraphTraversalService#DEFAULT_MAX_VISITED_NODES}); contract tests pass a tiny value to drive
     * the {@code trace.search_budget_exhausted} branch without a 100k-node fixture.
     */
    public RetrievalService withTraceNodeBudget(int traceNodeBudget) {
        this.traceNodeBudget = traceNodeBudget;
        return this;
    }

    /** Feature 531: the process seam of {@code impact}'s diff mode; tests count git processes through it. */
    public RetrievalService withImpactProcessLauncher(ProcessLauncher launcher) {
        this.impactProcessLauncher = launcher;
        return this;
    }

    /**
     * Feature 059: compose a {@code cluster_for_artifact} packet. Loads the
     * cluster snapshot per call (research R3); absent state returns
     * {@code clustering.not_indexed}; damaged state carries
     * explicit storage diagnostics without claiming that clustering is disabled.
     */
    public ClusterPacket clusterForArtifact(ClusterForArtifactRequest request) {
        return readVerified(() -> clusterForArtifactVerified(request));
    }

    private ClusterPacket clusterForArtifactVerified(ClusterForArtifactRequest request) {
        LoadedCluster loaded = loadClusterServiceOrNull();
        return clusterRetrievalService.clusterForArtifact(loaded.service(), loaded.generation(),
                this::getArtifact, request, loaded.freshness());
    }

    /** Feature 059: compose a {@code describe_cluster} packet (per-call snapshot load). */
    public ClusterPacket describeCluster(DescribeClusterRequest request) {
        return readVerified(() -> describeClusterVerified(request));
    }

    private ClusterPacket describeClusterVerified(DescribeClusterRequest request) {
        LoadedCluster loaded = loadClusterServiceOrNull();
        return clusterRetrievalService.describeCluster(loaded.service(), loaded.generation(),
                this::getArtifact, request, loaded.freshness());
    }

    /** Feature 059: compose a {@code list_clusters} page (per-call snapshot load). */
    public ClusterPacket listClusters(ListClustersRequest request) {
        return readVerified(() -> listClustersVerified(request));
    }

    private ClusterPacket listClustersVerified(ListClustersRequest request) {
        LoadedCluster loaded = loadClusterServiceOrNull();
        return clusterRetrievalService.listClusters(loaded.service(), loaded.generation(),
                request, loaded.freshness());
    }

    /**
     * Feature 111: compose the bounded {@code get_architecture} overview (read-model v0). Delegates to the
     * shared {@link io.effective.retrieval.core.runtime.architecture.ArchitectureOverviewService}, which
     * resolves the active snapshot + manifest via this service's stores and the cluster snapshot via the
     * existing per-call cluster load. Unbound/unindexed → {@code architecture.not_indexed} (never throws).
     */
    public io.effective.retrieval.core.runtime.architecture.ArchitectureOverview getArchitecture() {
        return readVerified(() -> getArchitectureVerified());
    }

    private io.effective.retrieval.core.runtime.architecture.ArchitectureOverview getArchitectureVerified() {
        return architectureOverviewService.overviewWithClusterState(projectRoot, graphSnapshotStore, manifestStore,
                this::loadClusterServiceOrNull);
    }

    /**
     * Feature 113: compose the bounded {@code get_test_coverage} view for {@code subjectId}. Delegates to the
     * shared {@link io.effective.retrieval.core.runtime.coverage.TestCoverageService}, which resolves the
     * active snapshot via this service's stores and derives confidence-labeled coverage from the persisted
     * {@code calls}/{@code tests} edges (NOT a re-run resolver). Unbound/unindexed/unknown subject →
     * {@code test_coverage.not_indexed} (never throws).
     */
    public io.effective.retrieval.core.runtime.coverage.TestCoverageView getTestCoverage(String subjectId) {
        return readVerified(() -> testCoverageService.coverage(projectRoot, subjectId, graphSnapshotStore, manifestStore));
    }

    /** Keep both the continuation and deferred response bound to one verified publication. */
    public io.effective.retrieval.core.runtime.coverage.CoveragePageRead getTestCoveragePage(
            String subjectId, io.effective.retrieval.core.runtime.coverage.CoveragePageRequest request) {
        return readVerified(() -> testCoverageService.page(projectRoot, subjectId, graphSnapshotStore, manifestStore, request));
    }

    /**
     * Feature 086: compose the bounded {@code assemble_fix_context} packet for {@code subjectId} (v1:
     * java.method). Delegates to the shared {@link io.effective.retrieval.core.runtime.fixcontext.FixContextService},
     * which resolves the active snapshot via this service's stores and projects the persisted
     * {@code calls}/{@code declares}/coverage edges (NOT a re-run resolver, NO LLM). Unbound/unindexed/unknown
     * subject → {@code fix_context.not_indexed}; non-java.method → {@code fix_context.unsupported_subject_kind}
     * (never throws).
     */
    public io.effective.retrieval.core.runtime.fixcontext.FixContextPacket assembleFixContext(String subjectId) {
        // Feature 168 (I4): route the no-budget call through the EVOLVED path (tokenBudget=null ⇒ the FULL
        // evolved packet, 256 KiB ceiling only). FR-001 — the evolve applies on EVERY ok packet, so NO served
        // entrypoint can emit an un-evolved ok packet (no testView/nextSteps back door).
        return assembleFixContext(subjectId, null,
                io.effective.retrieval.core.runtime.fixcontext.Intent.NEUTRAL);
    }

    /**
     * Feature 168: the EVOLVED {@code assemble_fix_context} packet for {@code subjectId} with an optional
     * {@code tokenBudget} (BYTES guarantee: actual serialized bytes ≤ {@code tokenBudget*4}, mandatory-excepted)
     * and an optional {@code intent} (Tier-2+ optional re-weighting only). {@code tokenBudget} null ⇒ NO token
     * budget applied (the full evolved packet, 256 KiB ceiling only). Composes the singleton {@code
     * recommend_tests} authority on the SAME snapshot via the shared {@code FixContextService}. Same error
     * envelopes as {@link #assembleFixContext(String)}.
     */
    public io.effective.retrieval.core.runtime.fixcontext.FixContextPacket assembleFixContext(
            String subjectId, Integer tokenBudget,
            io.effective.retrieval.core.runtime.fixcontext.Intent intent) {
        return readVerified(() -> assembleFixContextVerified(subjectId, tokenBudget, intent));
    }

    private io.effective.retrieval.core.runtime.fixcontext.FixContextPacket assembleFixContextVerified(
            String subjectId, Integer tokenBudget,
            io.effective.retrieval.core.runtime.fixcontext.Intent intent) {
        return fixContextService.assemble(projectRoot, subjectId, tokenBudget, intent, graphSnapshotStore);
    }

    /**
     * Feature 212 (RC1a): compose the bounded {@code assemble_review_context} packet for {@code roleToken} +
     * {@code targets}. Delegates to the shared {@link
     * io.effective.retrieval.core.runtime.review.AssembleReviewContextService} (the SAME path the CLI
     * {@code review-context} command uses), which resolves the active snapshot via this service's stores.
     * Unbound/unindexed → honest {@code NOT_INDEXED} envelope; unsupported role → {@code role.not_available};
     * empty targets → {@code targets.empty}; {@code execution.mode=advisory} degrades to packet-only. Never
     * throws.
     */
    public io.effective.retrieval.core.api.model.review.ReviewPacket assembleReviewContext(
            String roleToken,
            java.util.List<io.effective.retrieval.core.api.model.review.ReviewTarget> targets,
            java.util.List<io.effective.retrieval.core.api.model.review.ReviewFragment> fragments,
            io.effective.retrieval.core.api.model.review.ReviewControls controls,
            io.effective.retrieval.core.api.model.review.ReviewExecution execution,
            String cursor) {
        return assembleReviewContext(roleToken, targets, fragments, controls, execution, cursor,
                java.util.List.of());
    }

    /** Feature 215: overload carrying structured architecture claims. */
    public io.effective.retrieval.core.api.model.review.ReviewPacket assembleReviewContext(
            String roleToken,
            java.util.List<io.effective.retrieval.core.api.model.review.ReviewTarget> targets,
            java.util.List<io.effective.retrieval.core.api.model.review.ReviewFragment> fragments,
            io.effective.retrieval.core.api.model.review.ReviewControls controls,
            io.effective.retrieval.core.api.model.review.ReviewExecution execution,
            String cursor,
            java.util.List<io.effective.retrieval.core.api.model.review.ClaimInput> claims) {
        return readVerified(() -> assembleReviewContextVerified(roleToken, targets, fragments, controls, execution, cursor, claims));
    }

    private io.effective.retrieval.core.api.model.review.ReviewPacket assembleReviewContextVerified(
            String roleToken,
            java.util.List<io.effective.retrieval.core.api.model.review.ReviewTarget> targets,
            java.util.List<io.effective.retrieval.core.api.model.review.ReviewFragment> fragments,
            io.effective.retrieval.core.api.model.review.ReviewControls controls,
            io.effective.retrieval.core.api.model.review.ReviewExecution execution,
            String cursor,
            java.util.List<io.effective.retrieval.core.api.model.review.ClaimInput> claims) {
        return reviewContextService().assemble(projectRoot, roleToken, targets, fragments, controls, execution,
                cursor, graphSnapshotStore, claims);
    }

    /** Lazily build the review service so it captures the injected (factory-wired) structure service. */
    private io.effective.retrieval.core.runtime.review.AssembleReviewContextService reviewContextService() {
        io.effective.retrieval.core.runtime.review.AssembleReviewContextService local = reviewContextService;
        if (local == null) {
            io.effective.retrieval.core.runtime.review.ReviewContextAssembler assembler =
                    new io.effective.retrieval.core.runtime.review.ReviewContextAssembler(
                            structureService,
                            new io.effective.retrieval.core.runtime.coverage.TestCoverageReadModel(),
                            graphTraversal == null ? new GraphTraversalService() : graphTraversal);
            io.effective.retrieval.core.runtime.review.ReviewTargetSearch search =
                    artifactSearch == null
                            ? new EmptyReviewTargetSearch()
                            : new io.effective.retrieval.core.runtime.review.LuceneReviewTargetSearch(
                                    artifactSearch);
            io.effective.retrieval.core.runtime.review.TargetResolver resolver =
                    new io.effective.retrieval.core.runtime.review.TargetResolver(search);
            // Feature 216 (RC3): discover the optional LLM executor (ServiceLoader; default Noop) + load its
            // off-by-default config from pluginSettings.review-llm. Default builds link no executor / no network.
            io.effective.retrieval.core.api.model.review.ReviewExecutor reviewExecutor =
                    io.effective.retrieval.core.runtime.review.ReviewExecutorRegistry.fromServiceLoader();
            io.effective.retrieval.core.api.model.review.ReviewExecutorConfig reviewConfig =
                    loadReviewLlmConfig();
            // Feature 220: pass this service's Lucene-backed artifact lookup (the SAME one get_code_fragment
            // uses) so the advisory body-resolver resolves bodies with a non-empty, project-root-relative path.
            local = new io.effective.retrieval.core.runtime.review.AssembleReviewContextService(resolver,
                    assembler, reviewExecutor, reviewConfig, this::getArtifact);
            reviewContextService = local;
        }
        return local;
    }

    /** Feature 216 (RC3): load {@code pluginSettings.review-llm} (default disabled). Never throws. */
    @SuppressWarnings("unchecked")
    private io.effective.retrieval.core.api.model.review.ReviewExecutorConfig loadReviewLlmConfig() {
        Map<String, Object> pluginSettings;
        try {
            pluginSettings = negativeProfileLoader.loadPluginSettings(projectRoot, new ArrayList<>());
        } catch (RuntimeException ex) {
            return io.effective.retrieval.core.api.model.review.ReviewExecutorConfig.disabled();
        }
        Object block = pluginSettings == null ? null : pluginSettings.get("review-llm");
        if (!(block instanceof Map<?, ?> m)) {
            return io.effective.retrieval.core.api.model.review.ReviewExecutorConfig.disabled();
        }
        return parseReviewLlmConfig(m);
    }

    /**
     * Feature 216 + 232: parse the {@code pluginSettings.review-llm} block into a
     * {@link io.effective.retrieval.core.api.model.review.ReviewExecutorConfig}. Package-private + pure so the
     * profile-key contract (incl. Feature-232 {@code contextTokens}: {@code Number→intValue}, else default;
     * non-positive → default via the record's coercion) is directly testable.
     */
    static io.effective.retrieval.core.api.model.review.ReviewExecutorConfig parseReviewLlmConfig(
            Map<?, ?> m) {
        boolean enabled = Boolean.TRUE.equals(m.get("enabled"));
        // No URL literal here: keep core-runtime network-free (offline smoke invariant). A blank baseUrl lets
        // the (off-by-default) executor module supply its own local default.
        String baseUrl = m.get("baseUrl") == null ? "" : String.valueOf(m.get("baseUrl"));
        String model = m.get("model") == null ? "" : String.valueOf(m.get("model"));
        double temperature = m.get("temperature") instanceof Number n ? n.doubleValue() : 0.0;
        int timeoutSeconds = m.get("timeoutSeconds") instanceof Number n ? n.intValue() : 60;
        List<String> dimensions = new ArrayList<>();
        if (m.get("dimensions") instanceof List<?> ds) {
            for (Object d : ds) {
                if (d != null) {
                    dimensions.add(String.valueOf(d));
                }
            }
        }
        // Feature 232 (RC3.2): the model's context window used to bound the advisory prompt; absent or
        // non-positive → default (the record coerces a non-positive value, so a typo cannot zero the budget).
        int contextTokens = m.get("contextTokens") instanceof Number n
                ? n.intValue()
                : io.effective.retrieval.core.api.model.review.ReviewExecutorConfig.DEFAULT_CONTEXT_TOKENS;
        // Feature 238: per-role prompt-body overrides (role → string) + per-role dimension overrides
        // (role → list<string>). Malformed shapes are ignored (never throw): a non-map block, a non-string
        // prompt value, or a non-list dimension value is skipped.
        Map<String, String> rolePrompts = new LinkedHashMap<>();
        if (m.get("rolePrompts") instanceof Map<?, ?> rp) {
            for (Map.Entry<?, ?> e : rp.entrySet()) {
                if (e.getKey() != null && e.getValue() instanceof String s) {
                    rolePrompts.put(String.valueOf(e.getKey()), s);
                }
            }
        }
        Map<String, List<String>> roleDimensions = new LinkedHashMap<>();
        if (m.get("roleDimensions") instanceof Map<?, ?> rd) {
            for (Map.Entry<?, ?> e : rd.entrySet()) {
                if (e.getKey() != null && e.getValue() instanceof List<?> ds) {
                    List<String> vals = new ArrayList<>();
                    for (Object d : ds) {
                        if (d != null) {
                            vals.add(String.valueOf(d));
                        }
                    }
                    roleDimensions.put(String.valueOf(e.getKey()), vals);
                }
            }
        }
        // Feature 240: opt-in constrained JSON output (response_format json_schema); default false.
        boolean constrainedOutput = m.get("constrainedOutput") instanceof Boolean b && b;
        return new io.effective.retrieval.core.api.model.review.ReviewExecutorConfig(
                enabled, baseUrl, model, temperature, timeoutSeconds, dimensions, contextTokens,
                rolePrompts, roleDimensions, constrainedOutput);
    }

    /** A null-object search port for the bare {@code new RetrievalService()} facade (no Lucene wired). */
    private static final class EmptyReviewTargetSearch
            implements io.effective.retrieval.core.runtime.review.ReviewTargetSearch {
        @Override
        public java.util.List<io.effective.retrieval.core.api.model.review.Candidate> byName(
                String name, int cap) {
            return java.util.List.of();
        }

        @Override
        public java.util.List<io.effective.retrieval.core.api.model.review.Candidate> byPath(
                String path, int cap) {
            return java.util.List.of();
        }
    }

    /**
     * Feature 181 (FR-012): compose the standalone {@code risk} block for {@code subjectId} via the SAME
     * shared {@code FixContextService} loader+provider+engine the {@code assemble_fix_context} embed uses
     * (one service path). Returns the {@code RiskBlock} or null on a not-indexed/unsupported-subject envelope.
     */
    public io.effective.retrieval.core.runtime.fixcontext.risk.RiskBlock risk(String subjectId) {
        return readVerified(() -> riskVerified(subjectId));
    }

    private io.effective.retrieval.core.runtime.fixcontext.risk.RiskBlock riskVerified(String subjectId) {
        return fixContextService.risk(projectRoot, subjectId, graphSnapshotStore);
    }

    /**
     * Feature 335: the search controls the {@code assemble_related_context} seed port hands to the shared
     * search path — the row budget the assembler computed, plus the caller's artifact-kind inclusion set.
     *
     * <p><b>Named rather than inlined in the lambda, because this is the defect site.</b> Pre-335 the lambda
     * dropped its {@code maxResults} argument and could not express a kind at all; a lambda body cannot be
     * asserted, and the arity's effect is invisible end-to-end whenever three or more leading rows resolve
     * (the seed loop breaks at three). Sabotage confirmed it: removing {@code withMaxResults} here left every
     * other test in the feature green. See {@code SeedSearchControlsTest}.
     *
     * <p>Kinds ride {@link QueryFilters}, not the positional single-{@code String} {@code kindFilter}
     * argument, which would silently drop every kind after the first. No branch is needed for inertness:
     * with an empty set the filters are value-equal to {@link QueryFilters#empty()}, which
     * {@link RetrievalControls#defaults()} already carries — a guard could rot, a value equality cannot.
     */
    static RetrievalControls seedSearchControls(int maxResults, Set<String> allowedKinds) {
        return RetrievalControls.defaults()
                .withMaxResults(maxResults)
                .withQueryFilters(new QueryFilters(
                        allowedKinds == null ? Set.of() : allowedKinds,
                        Set.of(), Set.of(), Set.of(), TestScope.ANY, Set.of()));
    }

    /**
     * Feature 336 (ROADMAP #122, FR-001/FR-001a): run the shared BM25 suppression policy over the seed
     * search's <b>full</b> candidate list, then take the {@code maxResults} window — in that order.
     *
     * <p><b>The order is the requirement, not an implementation detail.</b> Every served agent surface
     * applies feature 133's negative-control suppression and feature 296's message-bundle demotion to the
     * full candidate list before pagination ({@code AgentSearchReadModel:202-215}). The packet's seed
     * search did neither: it took raw candidates and windowed them, so a packet could anchor on a row that
     * every other surface drops. Windowing first and suppressing afterwards would fix the precision defect
     * for rows already inside the window while silently keeping the recall one — a survivor sitting past
     * {@code maxResults} could never be promoted into it.
     *
     * <p>Both views are windowed at the same width from the same fetch. {@code postPolicyHits} is the
     * actual result; {@code prePolicyHits} is the counterfactual the pre-336 build served, which is what
     * the assembler compares against to decide whether suppression displaced an anchor. Windowing the
     * pre-policy view is required rather than tidy: the candidate fetch is <b>not</b> bounded by
     * {@code bm25MaxCandidates} (that caps only the BM25 phase, {@code LuceneArtifactSearch:840}, while
     * probe and content matching search to {@code numDocs()}), and comparing against an unwindowed list
     * would assert a pre-policy anchor the old build could never have reached.
     *
     * <p>Named and package-private rather than inlined, for the reason 335 extracted
     * {@link #seedSearchControls}: a lambda body cannot be asserted, and this is the site where a dropped
     * argument goes unnoticed.
     */
    static io.effective.retrieval.core.runtime.context.RelatedContextAssembler.SeedSearchHits
            applySeedSuppression(List<RankedResult> rawCandidates, String query, int maxResults,
                    RetrievalControls controls, Bm25SuppressionPolicy.LiteralTextLookup textLookup) {
        // NOTE on recallFloor: this method reads it from the controls, and the seed path pins it OFF
        // (SeedSearchControlsTest). That pin is load-bearing for the disclosure bits, not merely for
        // parity — with the floor ON the policy can return a REBUILT, re-banded list carrying
        // droppedCount() == 0 in the same relative order, so both disclosure quantities would read
        // "nothing happened" about a list that was materially rebuilt. If a future caller ever turns the
        // floor on for this path, the FR-014 predicate needs a third arm before it does.
        List<RankedResult> raw = rawCandidates == null ? List.of() : rawCandidates;
        Bm25SuppressionPolicy.SuppressionResult result = new Bm25SuppressionPolicy(textLookup).apply(
                raw, query, controls.includeFuzzyMatches(), controls.recallFloor(), controls.roleDemote());
        // "Reordered", not "ran": feature 296 rebuilds the list whenever a higher-value co-match exists,
        // even when the message-bundle rows were already last. Order is how seeds are chosen, so an order
        // that did not change moved no anchor and is not material here.
        boolean roleDemotionReordered = !isArtifactIdSubsequence(raw, result.results());
        return new io.effective.retrieval.core.runtime.context.RelatedContextAssembler.SeedSearchHits(
                result.results().stream().limit(maxResults).toList(),
                raw.stream().limit(maxResults).toList(),
                result.droppedCount(),
                roleDemotionReordered);
    }

    /**
     * Feature 336: true iff every {@code artifactId} in {@code after} appears in {@code before} in the same
     * relative order. Feature 133 drops rows and so yields a subsequence; feature 296 moves rows and so does
     * not; a confidence recap touches neither membership nor order and so does.
     */
    private static boolean isArtifactIdSubsequence(List<RankedResult> before, List<RankedResult> after) {
        int index = 0;
        for (RankedResult row : after) {
            while (index < before.size() && !before.get(index).artifactId().equals(row.artifactId())) {
                index++;
            }
            if (index == before.size()) {
                return false;
            }
            index++;
        }
        return true;
    }

    /**
     * Feature 336: the production {@code assemble_related_context} seed port. Fetches candidates through
     * the shared candidate path and hands the <b>whole</b> list to {@link #applySeedSuppression}.
     *
     * <p>It deliberately does not call {@link #searchArtifacts}, which windows before returning
     * ({@code :836-838}) and whose other callers are not this port.
     */
    io.effective.retrieval.core.runtime.context.RelatedContextAssembler.SeedSearchHits seedSearch(
            String query, int maxResults, Set<String> allowedKinds) {
        RetrievalControls controls = seedSearchControls(maxResults, allowedKinds);
        // Feature 385: ONE search, read for both its rows and its bounds. Searching twice would be
        // two different queries as far as any concurrent index change is concerned, and would double
        // the cost of the path this feature exists to keep working.
        io.effective.retrieval.index.lucene.LuceneArtifactSearch.BoundedCandidates bounded =
                artifactSearch == null ? null
                        : artifactSearch.searchCandidatesWithBounds(query, null, null, controls);
        List<RankedResult> candidates = bounded == null
                ? searchArtifactCandidates(query, null, null, controls) : bounded.results();
        io.effective.retrieval.core.runtime.context.RelatedContextAssembler.SeedSearchHits hits =
                applySeedSuppression(candidates, query, maxResults, controls, this::literalTexts);
        if (bounded == null || bounded.bounds().isEmpty()) {
            return hits;
        }
        return new io.effective.retrieval.core.runtime.context.RelatedContextAssembler.SeedSearchHits(
                hits.postPolicyHits(), hits.prePolicyHits(), hits.droppedCount(),
                hits.roleDemotionReordered(), bounded.bounds());
    }

    /**
     * Feature 180: compose the deterministic, LLM-free {@code assemble_related_context} packet. Reuses this
     * service's search phases (seed discovery), the active graph snapshot (≤2-hop expansion + relationship
     * paths), and the shared {@code FixContextService} (the embedded {@code changeSurface} WIRE projection
     * for method+modify). Unbound/unindexed → a freshness-stamped, honestly-empty packet (never throws).
     */
    public io.effective.retrieval.core.runtime.context.RelatedContextResponse assembleRelatedContext(
            io.effective.retrieval.core.runtime.context.RelatedContextRequest request) {
        return readVerified(() -> assembleRelatedContextVerified(request));
    }

    private io.effective.retrieval.core.runtime.context.RelatedContextResponse assembleRelatedContextVerified(
            io.effective.retrieval.core.runtime.context.RelatedContextRequest request) {
        RetrievalStatus status = status();
        String freshness = status.freshness();
        // Feature 395 (ROADMAP #297, FR-001/FR-002/FR-003): the packet prompt CEILING, checked here
        // and nowhere else -- before the snapshot load, the assembler, intent interpretation and the
        // seed branch. The only work performed on an over-ceiling prompt is counting its length. Why
        // THIS method and not `seedSearch` (which a supplied seed id skips entirely), and why the
        // value is what it is: `PacketPromptBounds.CEILING`'s javadoc. AFTER `status()`, which is not
        // prompt-derived: the refusal needs the freshness and the generations, and the STATUS is
        // where they come from -- reading this class's own fields instead made a refusal on a bound
        // server report `generationId: null` beside served packets naming a real generation. A blank
        // prompt never reaches here (RelatedContextRequest rejects it), so an over-ceiling run of
        // whitespace keeps the required-prompt error rather than becoming a refusal.
        int promptCodePoints = request.prompt().codePointCount(0, request.prompt().length());
        if (promptCodePoints > io.effective.retrieval.core.api.model.PacketPromptBounds.CEILING) {
            return io.effective.retrieval.core.runtime.context.PromptCeilingRefusal.packet(
                    promptCodePoints, request.intent(), status.graphGenerationId(),
                    "index:" + status.artifactGenerationId() + ":" + status.graphGenerationId(),
                    freshness);
        }
        io.effective.retrieval.core.api.model.GraphSnapshot snapshot = null;
        if (isWired() && projectRoot != null && graphSnapshotStore != null
                && Files.exists(IndexingCoordinator.graphSnapshotPath(projectRoot))) {
            try {
                snapshot = graphSnapshotStore.load(IndexingCoordinator.graphSnapshotPath(projectRoot));
            } catch (RuntimeException ex) {
                snapshot = null;
            }
        }
        String artifactGen = snapshot != null ? snapshot.artifactGenerationId() : artifactGenerationId;
        String graphGen = snapshot != null ? snapshot.graphGenerationId() : graphGenerationId;
        String snapshotId = "index:" + artifactGen + ":" + graphGen;

        // Feature 336: a method reference to the named member, never an inline body — the arity defect 335
        // removed lived in a lambda precisely because a lambda body cannot be asserted.
        io.effective.retrieval.core.runtime.context.RelatedContextAssembler.SearchPort searchPort =
                this::seedSearch;
        io.effective.retrieval.core.runtime.context.RelatedContextAssembler.FixContextPort fixPort =
                subjectId -> {
                    io.effective.retrieval.core.runtime.fixcontext.FixContextPacket packet =
                            fixContextService.assemble(projectRoot, subjectId, null,
                                    io.effective.retrieval.core.runtime.fixcontext.Intent.MODIFY_BEHAVIOR,
                                    graphSnapshotStore);
                    return io.effective.retrieval.core.runtime.fixcontext.ChangePacketWire.toWire(packet);
                };
        io.effective.retrieval.core.runtime.context.RelatedContextAssembler assembler =
                new io.effective.retrieval.core.runtime.context.RelatedContextAssembler(
                        searchPort, snapshot, fixPort, packetExpansionPolicy, graphGen, snapshotId, freshness,
                        // Feature 339: the assembler needs the registry to fold the posture of the
                        // expansion policy's followed-type table. This field IS populated on every
                        // production service — RetrievalRuntimeFactory:130 calls withEdgeTypeRegistry —
                        // so the earlier claim that it had no production writer was wrong; the 7-arg ctor
                        // used here was the whole defect.
                        edgeTypeRegistry);
        return assembler.assemble(request);
    }

    /**
     * Feature 151: compose the bounded {@code validate_refactoring} result for {@code subjectId} +
     * {@code changeType}. Delegates to the shared
     * {@link io.effective.retrieval.core.runtime.validate.ValidateRefactoringService}, which resolves the
     * active snapshot via this service's stores and projects the persisted typed links (NO resolver, NO LLM).
     * Unbound/unindexed/unknown subject → {@code validate_refactoring.not_indexed}; unsupported kind →
     * {@code validation.unsupported_subject_kind}; bad change type → {@code validation.unsupported_change_type}
     * (never throws, never SAFE on an error path).
     */
    public io.effective.retrieval.core.runtime.validate.ValidationResult validateRefactoring(
            String subjectId, String changeType, String newName, String newSignature, String newPath,
            boolean includeInferred) {
        return readVerified(() -> validateRefactoringVerified(subjectId, changeType, newName, newSignature, newPath, includeInferred));
    }

    private io.effective.retrieval.core.runtime.validate.ValidationResult validateRefactoringVerified(
            String subjectId, String changeType, String newName, String newSignature, String newPath,
            boolean includeInferred) {
        return validateRefactoringService.validate(projectRoot, subjectId, changeType, newName, newSignature,
                newPath, includeInferred, graphSnapshotStore);
    }

    /**
     * Feature 152: compose the bounded {@code recommend_tests} result for a CHANGE-SET ({@code artifactIds}).
     * Delegates to the shared
     * {@link io.effective.retrieval.core.runtime.recommendtests.RecommendTestsService}, which resolves the
     * active snapshot via this service's stores and projects the persisted typed links (NO resolver, NO LLM,
     * NO score). Unbound/unindexed → {@code recommend_tests.not_indexed}; empty change-set →
     * {@code validation.empty_artifact_ids}; >50 → {@code validation.too_many_artifacts}; a resolvable
     * snapshot with unknown/unsupported ids stays {@code ok} with per-artifact gaps (never throws).
     */
    public io.effective.retrieval.core.runtime.recommendtests.RecommendTestsResult recommendTests(
            java.util.List<String> artifactIds, boolean includeExtended, int maxTestsPerTier) {
        return readVerified(() -> recommendTestsVerified(artifactIds, includeExtended, maxTestsPerTier));
    }

    private io.effective.retrieval.core.runtime.recommendtests.RecommendTestsResult recommendTestsVerified(
            java.util.List<String> artifactIds, boolean includeExtended, int maxTestsPerTier) {
        return recommendTestsService.recommend(projectRoot, artifactIds, includeExtended, maxTestsPerTier,
                graphSnapshotStore, manifestStore);
    }

    /**
     * Feature 191: compose one bounded, deterministic {@code find_unreferenced} page (negative search:
     * {@code no_test} / {@code no_incoming} / {@code orphan}). Delegates to the shared
     * {@link io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedService}, which pins the
     * active snapshot EXACTLY ONCE (182 lesson) and resolves the current generation's manifest
     * active-plugin list for the FR-015/FR-016 provenance + clean-negative honesty. Unbound/unindexed →
     * {@code find_unreferenced.not_indexed}; never throws.
     */
    public io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedResult findUnreferenced(
            io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedRequest request) {
        return readVerified(() -> findUnreferencedVerified(request));
    }

    private io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedResult findUnreferencedVerified(
            io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedRequest request) {
        // Feature 235 (FR-001): pass the honest per-call freshness verdict (status().freshness(),
        // recomputed from the on-disk manifest — the SAME source impact uses) instead of the stale
        // process-level `freshness` field, which echoed NOT_INDEXED on loaded indexes (FU-192-1 lie).
        return findUnreferencedService.find(projectRoot, request, graphSnapshotStore, manifestStore,
                edgeTypeRegistry, status().freshness(), entrypointKindRegistry);
    }

    /**
     * Feature 236: compose the bounded, deterministic {@code detect_smells} response (the
     * {@code dependency.cycle}/{@code dependency.hub}/{@code dependency.unstable} family) over the active
     * snapshot. Resolves the active snapshot EXACTLY ONCE (the same on-disk path {@code findUnreferenced}
     * uses) and passes the honest per-call freshness ({@code status().freshness()}, feature 235). Read-only;
     * {@code snapshot==null} → {@code detect_smells.not_indexed}; loaded-but-empty → honest empty success.
     */
    public io.effective.retrieval.core.api.model.smell.DetectSmellsResult detectSmells(
            io.effective.retrieval.core.runtime.smells.DetectSmellsRequest request) {
        return readVerified(() -> detectSmellsVerified(request));
    }

    private io.effective.retrieval.core.api.model.smell.DetectSmellsResult detectSmellsVerified(
            io.effective.retrieval.core.runtime.smells.DetectSmellsRequest request) {
        GraphSnapshot snapshot = resolveActiveSnapshot();
        // Feature 268: thread the edge-type registry (for the link.dangling opt-in) and the entrypoint-kind
        // registry (for the artifact.orphan exclusion) into the shared service path.
        return graphSmellService.detectSmells(snapshot, status().freshness(), request, edgeTypeRegistry,
                entrypointKindRegistry);
    }

    /**
     * Feature 321: the shared {@code check_facts} path — THE one service entry point behind both the
     * MCP tool and the CLI command (Principle V). Resolves the active snapshot exactly once and
     * passes the honest per-call freshness and generation, so a caller can tell a stale verdict from
     * a wrong one.
     *
     * <p>Cycle facts are supplied as an oracle rather than imported: the claim engine lives in its
     * own package precisely so it does not depend on the review packet.
     *
     * @throws io.effective.retrieval.core.runtime.claims.NotIndexedException when nothing is indexed
     *         — never a batch of negative verdicts
     */
    public io.effective.retrieval.core.api.model.claims.ClaimBatchResult checkFacts(
            java.util.List<io.effective.retrieval.core.api.model.claims.FactClaim> claims) {
        return readVerified(() -> checkFactsVerified(claims));
    }

    private io.effective.retrieval.core.api.model.claims.ClaimBatchResult checkFactsVerified(
            java.util.List<io.effective.retrieval.core.api.model.claims.FactClaim> claims) {
        GraphSnapshot snapshot = resolveActiveSnapshot();
        io.effective.retrieval.core.runtime.claims.ModuleCycleOracle cycles =
                io.effective.retrieval.core.runtime.review.ArchitectureCycleOracle.of(snapshot);
        return checkFactsService.check(snapshot, edgeTypeRegistry, cycles, claims,
                status().freshness(), status().graphGenerationId());
    }

    /** Bound, opt-in companion projection. The regular search and traversal contracts are unchanged. */
    public byte[] incomingEvidence(String rootHash, String generation, List<String> ids, String relation) {
        return readVerified(() -> incomingEvidence.readBound(projectRoot, graphSnapshotStore, status(),
                rootHash, generation, ids, relation));
    }

    /** Feature 236: resolve the active on-disk graph snapshot EXACTLY ONCE (mirrors find_unreferenced). */
    private GraphSnapshot resolveActiveSnapshot() {
        if (projectRoot == null || graphSnapshotStore == null) {
            return null;
        }
        Path snapshotPath = IndexingCoordinator.graphSnapshotPath(projectRoot);
        if (!Files.exists(snapshotPath)) {
            return null;
        }
        try {
            return graphSnapshotStore.load(snapshotPath);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /**
     * Feature 193: deterministic {@code explain_stack_trace} — parse a raw Java stack trace and
     * resolve every frame against the pinned snapshot via the pinned ladder, plus the
     * deterministic "where to start" recommendation. Delegates to the shared
     * {@link io.effective.retrieval.core.runtime.stacktrace.StackTraceExplainService}, which pins
     * the active snapshot EXACTLY ONCE (182 lesson). Read-only; unbound/unindexed →
     * {@code explain_stack_trace.not_indexed}; empty input →
     * {@code explain_stack_trace.invalid_input}; never throws.
     */
    public io.effective.retrieval.core.runtime.stacktrace.StackTraceExplainResult explainStackTrace(
            String stackTrace) {
        return stackTraceExplainService.explain(projectRoot, stackTrace, graphSnapshotStore, freshness);
    }

    /** Feature 193: the explicit-raw-size variant for the CLI {@code --file} capped-read path. */
    public io.effective.retrieval.core.runtime.stacktrace.StackTraceExplainResult explainStackTrace(
            String stackTrace, long rawSizeBytes) {
        return readVerified(() -> explainStackTraceVerified(stackTrace, rawSizeBytes));
    }

    private io.effective.retrieval.core.runtime.stacktrace.StackTraceExplainResult explainStackTraceVerified(
            String stackTrace, long rawSizeBytes) {
        return stackTraceExplainService.explain(projectRoot, stackTrace, rawSizeBytes,
                graphSnapshotStore, freshness);
    }

    /**
     * Feature 149: the bounded {@code get_code_fragment} entry point. Binds the project root and the
     * current {@link #getArtifact} function, then delegates to the shared
     * {@link io.effective.retrieval.core.runtime.source.SourceFragmentService}. READ-ONLY: no
     * indexing, no graph access. Never throws; on error the returned
     * {@link io.effective.retrieval.core.runtime.source.FragmentResult} has {@code content==null}
     * and a single ERROR diagnostic.
     *
     * @param projectRoot     bound project root; source paths resolved relative to this
     * @param artifactId      the artifact ID to fetch a fragment for
     * @param evidenceIndex   0-based evidence index (null = primary = 0)
     * @param contextLines    extra context lines around the range (clamped: negative→0, >10→10)
     * @param maxResponseSize response byte budget (transport-layer concern; supplied by the caller)
     * @return a {@link io.effective.retrieval.core.runtime.source.FragmentResult} — never null
     */
    public io.effective.retrieval.core.runtime.source.FragmentResult getCodeFragment(
            Path projectRoot,
            String artifactId,
            Integer evidenceIndex,
            int contextLines,
            int maxResponseSize
    ) {
        return readVerified(() -> getCodeFragmentVerified(projectRoot, artifactId, evidenceIndex, contextLines, maxResponseSize));
    }

    private io.effective.retrieval.core.runtime.source.FragmentResult getCodeFragmentVerified(
            Path projectRoot,
            String artifactId,
            Integer evidenceIndex,
            int contextLines,
            int maxResponseSize
    ) {
        return new io.effective.retrieval.core.runtime.source.SourceFragmentService()
                .getFragment(projectRoot, artifactId, evidenceIndex, contextLines, maxResponseSize,
                        this::getArtifact);
    }

    /** Per-call typed availability shared by all cluster consumers. */
    private LoadedCluster loadClusterServiceOrNull() {
        if (!isWired() || projectRoot == null) {
            return new LoadedCluster(null, "not-indexed", List.of());
        }
        String currentGeneration = artifactSearch.currentGenerationId().orElseGet(() ->
                manifestStore.load(IndexingCoordinator.manifestPath(projectRoot))
                        .map(IndexingManifest::generationId).orElse(null));
        return ClusterStateLoader.load(IndexingCoordinator.workspacePath(projectRoot), currentGeneration);
    }

    /**
     * Feature 058: compose a bounded {@code describe_artifact_structure} packet on
     * demand. Owns freshness detection + snapshot load; delegates composition to the
     * shared {@link ArtifactStructureService}. Never calls {@code linksUnboundedScan()}.
     */
    public ArtifactStructure describeStructure(StructureRequest request) {
        return readVerified(() -> describeStructureVerified(request));
    }

    private ArtifactStructure describeStructureVerified(StructureRequest request) {
        RetrievalStatus currentStatus = status();
        String generation = currentStatus.artifactGenerationId() == null
                ? "not-indexed" : currentStatus.artifactGenerationId();
        if (isWired()) {
            if ("NOT_INDEXED".equals(currentStatus.freshness())) {
                return structureEnvelope(generation, "index.not_indexed",
                        "describe_artifact_structure requires an indexed project.");
            }
            GraphSnapshot snapshot;
            try {
                snapshot = graphSnapshotStore.load(IndexingCoordinator.graphSnapshotPath(projectRoot));
            } catch (RuntimeException ex) {
                return structureEnvelope(generation, "retrieval.stale_generation",
                        "Graph snapshot is missing or unreadable.");
            }
            List<Diagnostic> freshnessDiagnostics = new ArrayList<>();
            // Feature 345 (final-review I2): third instance of F1. On an INVALID generation the Lucene and
            // graph generations do NOT differ — the generation is current and merely incomplete — so this
            // WARN made an affirmative false statement. Keyed on the demoter set, matching the fix already
            // shipped at TraverseReadModel:143. A generation that is BOTH demoted and genuinely mismatched
            // loses this WARN; that ambiguity is the same one the traverse fix accepted, and the coverage
            // diagnostics (single producer) still ride on the status the caller reads.
            if (!"FRESH".equals(currentStatus.freshness())
                    && !StructuralPlausibilityRegistry.demotesToInvalid(currentStatus.diagnostics())) {
                freshnessDiagnostics.add(diagnostic("retrieval.stale_generation", DiagnosticSeverity.WARN,
                        "Lucene and graph generations differ.", generation));
            }
            // Feature 059: also load the cluster snapshot per call so the
            // FETCH_CLUSTER follow-up can be emitted when the subject is clustered.
            // Per research R6 (revised) the cluster service is passed PER CALL into
            // the 4-arg overload (not injected at construction).
            LoadedCluster cluster = loadClusterServiceOrNull();
            freshnessDiagnostics.addAll(cluster.freshness());
            // Feature 166 (C-1): load the negative-constraints config from the SAME pluginSettings the
            // assemble_fix_context surface uses, so disabledRules/downgradeToAdvisory/generatedPathGlobs and the
            // CLOSED negative.config.* warnings take effect on describe too.
            List<String> negativeWarnings = new ArrayList<>();
            io.effective.retrieval.core.runtime.negative.NegativeConstraintsConfig negativeConfig =
                    loadNegativeConstraintsConfig(negativeWarnings);
            return structureService.describe(snapshot, request, freshnessDiagnostics, cluster.service(),
                    negativeConfig, negativeWarnings);
        }
        // Lightweight in-memory mode (e.g. tests using addArtifacts): compose from the
        // in-memory artifact set; no persisted graph snapshot, so no relationships.
        String inMemoryGeneration = artifactGenerationId == null ? "in-memory" : artifactGenerationId;
        GraphSnapshot snapshot = new GraphSnapshotStore().build(inMemoryGeneration, inMemoryGeneration,
                artifacts, List.of());
        return structureService.describe(snapshot, request, List.of());
    }

    /**
     * Feature 166 (C-1): load {@code pluginSettings.negativeConstraints.*} for the describe surface, collecting
     * the CLOSED {@code negative.config.*} warnings. Mirrors {@code FixContextService.loadPluginSettings} →
     * {@code NegativeConstraintsConfig.fromProfile}. Never throws (DEFAULT-empty on load failure).
     */
    private io.effective.retrieval.core.runtime.negative.NegativeConstraintsConfig loadNegativeConstraintsConfig(
            List<String> negativeWarnings) {
        Map<String, Object> pluginSettings;
        try {
            pluginSettings = negativeProfileLoader.loadPluginSettings(projectRoot, new ArrayList<>());
        } catch (RuntimeException ex) {
            pluginSettings = Map.of();
        }
        return io.effective.retrieval.core.runtime.negative.NegativeConstraintsConfig
                .fromProfile(pluginSettings, negativeWarnings::add);
    }

    private ArtifactStructure structureEnvelope(String generation, String code, String message) {
        return new ArtifactStructure(generation, null, List.of(), List.of(), List.of(),
                List.of(diagnostic(code, DiagnosticSeverity.WARN, message, generation)),
                List.of(), List.of(), Confidence.INFERRED);
    }

    @Override
    public ArtifactLookupResult resolve(ResolutionQuery query) {
        return readVerified(() -> resolveVerified(query));
    }

    private ArtifactLookupResult resolveVerified(ResolutionQuery query) {
        String tableSelector = tableSelector(query);
        if (tableSelector != null) {
            DatabaseTableReferenceResolver.Resolution tableReference = resolveTableReference(tableSelector,
                    query.maxCandidates(), artifactGenerationId);
            if (tableReference.legacy()) {
                ResolutionState state = tableReference.ambiguous()
                        ? ResolutionState.AMBIGUOUS
                        : tableReference.candidates().isEmpty() ? ResolutionState.UNRESOLVED : ResolutionState.UNIQUE;
                return new ArtifactLookupResult(query, tableReference.candidates(), state,
                        tableReference.diagnostics());
            }
        }
        List<String> candidates = artifacts.stream()
                .filter(artifact -> query.artifactKinds().contains(artifact.kind()))
                .filter(artifact -> query.module() == null || query.module().equals(artifact.module()))
                .filter(artifact -> query.canonicalName() == null || query.canonicalName().equals(artifact.qualifiedName()))
                .filter(artifact -> query.name() == null || artifact.name().contains(query.name()) || artifact.id().contains(query.name()))
                .sorted(Comparator.comparing(Artifact::id))
                .limit(query.maxCandidates())
                .map(Artifact::id)
                .toList();
        ResolutionState state = candidates.isEmpty()
                ? ResolutionState.UNRESOLVED
                : candidates.size() == 1 ? ResolutionState.UNIQUE : ResolutionState.AMBIGUOUS;
        return new ArtifactLookupResult(query, candidates, state, List.of());
    }

    private RankedResult match(Artifact artifact, String query) {
        if (artifact.id().toLowerCase().equals(query)) {
            return result(artifact, MatchPhase.EXACT, 1.0, List.of("id"), "Exact artifact ID match");
        }
        String name = artifact.name().toLowerCase();
        String qualified = artifact.qualifiedName() == null ? "" : artifact.qualifiedName().toLowerCase();
        if (!query.isBlank() && (name.equals(query) || qualified.equals(query))) {
            return result(artifact, MatchPhase.PROBE, 1.0, List.of("name", "qualifiedName"),
                    "Deterministic identifier probe matched");
        }
        if (!query.isBlank() && (name.contains(query) || qualified.contains(query))) {
            return result(artifact, MatchPhase.PROBE, 0.85, List.of("name", "qualifiedName"),
                    "Partial deterministic identifier probe matched");
        }
        // Feature 054 T019a: the per-artifact "Query-local BM25 text match"
        // branch was removed. After FR-004, graph-derived artifacts carry an
        // empty searchableText, so this branch would return false for every
        // query. Lucene's BM25 phase at LuceneArtifactSearch.java:447 covers
        // the same use case for token-aligned queries (SC-009 coverage case:
        // searchableText="transferAmount handleRequest", query="transferamount"
        // — both legacy and Lucene paths match). Residual sub-token-substring
        // delta is documented in spec RC-006.
        return null;
    }

    private RankedResult result(
            Artifact artifact,
            MatchPhase phase,
            double score,
            List<String> matchedFields,
            String explanation
    ) {
        String qualifiedName = artifact.qualifiedName() == null ? "" : artifact.qualifiedName();
        String sourceLocation = artifact.sourceLocation() == null ? "" : artifact.sourceLocation();
        Object roleField = artifact.fields().get("role");
        String role = roleField instanceof String s ? s : null;
        return new RankedResult(artifact.id(), artifact.id(), artifact.name(), qualifiedName, phase, 1, score,
                matchedFields, sourceLocation, !sourceLocation.isBlank(), explanation,
                ResponseConfidenceCalculator.confidenceFromEvidence(artifact.evidence()), List.of(), null, null, null,
                null, null, role);
    }

    private int phaseOrder(MatchPhase phase) {
        // Feature 144: MUST mirror LuceneArtifactSearch.phaseOrder. The in-memory fallback never emits
        // CONTENT (no indexed content field), but the case is required for exhaustiveness + identical
        // ordering between the two search paths (FR-007/SC-004).
        return switch (phase) {
            case EXACT -> 0;
            case PROBE -> 1;
            case CONTENT -> 2;
            case BM25 -> 3;
            case GRAPH -> 4;
        };
    }

    // Feature 196 (L4/FR-007): package-private TEST counting seam around the size-bounding
    // serializer — null in production, set by SizeBoundingSerializeOnceTest to assert the
    // not-oversized fast path computes serializedBytes exactly ONCE and the oversized loop
    // recomputes the MUTATED list per iteration. No production behavior rides on it.
    Runnable serializedBytesProbe;

    // Feature 083 (Gate-2 Nit): the structural FULL-search byte estimate has a SINGLE source of truth in
    // ResponseEstimator.searchBytes; this thin delegator keeps the existing response-size BOUNDING call
    // sites readable while preventing the two formulas from drifting apart.
    private int serializedBytes(List<RankedResult> ranked) {
        if (serializedBytesProbe != null) {
            serializedBytesProbe.run();
        }
        return ResponseEstimator.searchBytes(ranked);
    }

    private boolean artifactExists(GraphSnapshot snapshot, String artifactId) {
        return artifactSearch.getById(artifactId).isPresent()
                || snapshot.exists(artifactId);
    }

    private boolean snapshotIsStale(GraphSnapshot snapshot) {
        return artifactSearch.currentGenerationId()
                .map(generation -> !generation.equals(snapshot.graphGenerationId()))
                .orElse(true);
    }

    // package-private for unit testing (testability seam); not part of the public API.
    // Feature 337 (SC-009): drift is otherwise reachable only through a full loadStoredIndex against a
    // real Lucene/snapshot generation mismatch, which would make the stacked-PARTIAL cell an expensive
    // integration test whose failure mode is dominated by fixture setup rather than by the behavior
    // under test. The stacked case must be ASSERTED, not argued from the order of two code blocks.
    void recordDriftForTest(String snapshotGenerationId) {
        this.driftDetectedOnLoad = true;
        this.loadedGraphGenerationId = snapshotGenerationId;
    }

    // package-private for unit testing (testability seam); not part of the public API
    GenerationFreshnessState impactFreshness(RetrievalStatus status) {
        return switch (status.freshness()) {
            case "FRESH", "CURRENT" -> GenerationFreshnessState.CURRENT;
            case "STALE" -> GenerationFreshnessState.STALE;
            // Feature 337 (FR-002a): "PARTIAL" previously fell through to NOT_INDEXED, so
            // GenerationFreshnessState.PARTIAL was a member NO production path could produce, and all
            // three pre-existing PARTIAL causes (missing index pieces, missing Lucene generation
            // metadata, generation drift) were reported to impact as "not indexed" while the walk
            // returned real hops. A result cannot honestly label itself un-indexed and carry evidence.
            case "PARTIAL" -> GenerationFreshnessState.PARTIAL;
            // Feature 345 (T071, FR-024/FR-029): INVALID is a BOUND, readable generation that must not
            // call itself fresh — not an absent one. Leaving it in `default` would tell `impact` the
            // project is un-indexed while the walk returns real hops, which is US4's contradiction under
            // a new name. `FAILED` stays in `default` deliberately (research D15).
            case CoverageVerdictEvaluator.INVALID -> GenerationFreshnessState.INVALID;
            default -> GenerationFreshnessState.NOT_INDEXED;
        };
    }

    private String originLabel(String artifactId) {
        if (artifactId == null) {
            return "<null>";
        }
        return artifactId.isBlank() ? "<blank>" : artifactId.trim();
    }

    private DatabaseTableReferenceResolver.Resolution resolveTableReference(
            String artifactId,
            int maxCandidates,
            String generationId
    ) {
        DatabaseTableReferenceResolver resolver = new DatabaseTableReferenceResolver();
        int boundedMax = Math.max(2, maxCandidates);
        if (artifactSearch != null) {
            return resolver.resolve(artifactId, artifactSearch::getById,
                    legacyId -> artifactSearch.findByLegacyId(legacyId, boundedMax + 1),
                    boundedMax, generationId);
        }
        return resolver.resolve(artifactId,
                id -> artifacts.stream().filter(artifact -> artifact.id().equals(id)).findFirst(),
                legacyId -> artifacts.stream()
                        .filter(artifact -> DatabaseTableReferenceResolver.TABLE_KIND.equals(artifact.kind()))
                        .filter(artifact -> legacyId.equalsIgnoreCase(String.valueOf(artifact.fields().get("legacyId"))))
                        .sorted(Comparator.comparing(Artifact::id))
                        .limit((long) boundedMax + 1)
                        .toList(),
                boundedMax,
                generationId);
    }

    private String tableSelector(ResolutionQuery query) {
        if (query == null || !query.artifactKinds().contains(DatabaseTableReferenceResolver.TABLE_KIND)) {
            return null;
        }
        if (isTableId(query.name())) {
            return query.name();
        }
        if (isTableId(query.canonicalName())) {
            return query.canonicalName();
        }
        Object artifactId = query.fields().get("artifactId");
        return isTableId(String.valueOf(artifactId)) ? String.valueOf(artifactId) : null;
    }

    private boolean isTableId(String value) {
        return value != null && value.trim().startsWith(DatabaseTableReferenceResolver.TABLE_KIND + ":");
    }

    /**
     * Feature 317: the not-indexed code, REUSED rather than minted. Already emitted by
     * {@code tracePath} and {@code traverse} in this class and consumed by
     * {@code ExplainRelatedFormatter} and {@code McpRetrievalFacade}.
     */
    static final String NOT_INDEXED_DIAGNOSTIC = SearchDiagnosticCodes.NOT_INDEXED;

    /**
     * Feature 317 (FR-003/FR-010): is there a usable local corpus for this query at all?
     *
     * <p>The condition is <b>corpus presence on the route this service will actually take</b>.
     * {@code searchArtifactCandidates} routes to Lucene whenever {@code artifactSearch != null} —
     * it does NOT fall back to the in-memory list when a Lucene instance is present but empty — so
     * the predicate mirrors that selection exactly rather than asking "is either corpus non-empty".
     * Read with no auto-bind and no snapshot load, so this feature never repeats feature 316's
     * connect-path hazard.
     *
     * <p><b>The route-faithful form is a third correction, from the final review.</b> An
     * "either corpus is non-empty" version reported the index usable when {@code artifactSearch}
     * was present but had no index and {@code artifacts} was non-empty — a state where the query
     * runs against a non-existent Lucene index, returns nothing, and the agent gets the false
     * request-side explanation this feature exists to remove. Latent rather than live (only
     * {@code addArtifacts} reaches it, and it has no production caller), but the predicate now
     * matches the router instead of approximating it.
     *
     * <p><b>The in-memory arm is a correction, and it was caught by the shipped
     * {@code PathFilterExcludedAllDiagnosticTest} suite.</b> An earlier version required a Lucene
     * index, which reported "not indexed" for a service holding a perfectly good in-memory corpus
     * and swallowed every request-side explanation those tests assert. Two different versions of
     * this predicate have now over-fired in two different ways, which is why the condition is stated
     * as "nothing to search by any route" rather than as a proxy for it.
     *
     * <p><b>Deliberately NOT keyed on the {@code freshness} field, and that is a correction made
     * during implementation rather than the original design.</b> An earlier version of this method
     * also returned true when {@code freshness} normalized to {@code NOT_INDEXED}. The shipped
     * {@code RetrievalServiceAgentResponseTest#wiredSearchForAgentReportsNoResultsForIndexedEmptyResultSet}
     * proved that wrong: a service can hold a live Lucene index full of artifacts while the field
     * still reads its {@code "NOT_INDEXED"} default, because the field tracks the manifest-backed
     * generation rather than whether anything is searchable. Gating on it produced a false "your
     * project is not indexed" for a corpus that was demonstrably present — the very mis-direction
     * this feature exists to remove, pointed the other way. Corpus presence is the question an agent
     * actually has, and it is directly observable.
     *
     * <p><b>A {@code STALE} index is not unusable</b> either: it is behind the working tree but
     * answerable, and it already owns {@code retrieval.stale_generation}. The stale branch returns
     * before control reaches here, so this method never sees it.
     */
    private boolean isIndexUnusable() {
        if (!isWired() && artifactSearch == null && artifacts.isEmpty()) {
            return true;
        }
        // Mirror searchArtifactCandidates' own route selection: Lucene when present, else in-memory.
        return artifactSearch != null ? !artifactSearch.hasIndex() : artifacts.isEmpty();
    }

    private boolean isWired() {
        return artifactSearch != null && graphTraversal != null && graphSnapshotStore != null
                && manifestStore != null && projectRoot != null;
    }

    private List<TraceHop> traceHops(GraphPath path) {
        List<TraceHop> hops = new ArrayList<>();
        for (int index = 0; index < path.artifactIds().size(); index++) {
            String artifactId = path.artifactIds().get(index);
            String sourceLocation = artifactSearch.getById(artifactId).map(Artifact::sourceLocation).orElse("");
            String linkType = index == 0 ? "" : path.edges().get(index - 1).type();
            String linkReason = index == 0 ? "" : path.edges().get(index - 1).reason();
            hops.add(new TraceHop(artifactId, sourceLocation == null ? "" : sourceLocation, linkType, linkReason));
        }
        return hops;
    }

    private Diagnostic diagnostic(String code, DiagnosticSeverity severity, String message, String generationId) {
        return new Diagnostic(code, severity, message, List.of(), null, List.of(),
                Diagnostic.GENERIC_RECOMMENDED_ACTION,
                generationId == null || generationId.isBlank() ? "not-indexed" : generationId, "core-runtime");
    }

    private Diagnostic flowDiagnostic(
            String code,
            DiagnosticSeverity severity,
            String message,
            List<String> affectedArtifactIds,
            String generationId,
            Map<String, Object> details
    ) {
        return new Diagnostic(code, severity, message, affectedArtifactIds, null, List.of(),
                "Inspect the flow request, controls, index freshness, or graph snapshot.",
                generationId == null || generationId.isBlank() ? "not-indexed" : generationId, "core-runtime",
                details);
    }

    public record TracePathResult(String freshness, List<List<String>> paths, List<TraceHop> hops, List<String> diagnostics) {
        public TracePathResult(String freshness, List<List<String>> paths) {
            this(freshness, paths, List.of());
        }

        public TracePathResult(String freshness, List<List<String>> paths, List<String> diagnostics) {
            this(freshness, paths, List.of(), diagnostics);
        }

        public TracePathResult {
            paths = List.copyOf(paths == null ? List.of() : paths);
            hops = List.copyOf(hops == null ? List.of() : hops);
            diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
        }
    }

    public record TraceHop(String artifactId, String sourceLocation, String linkType, String linkReason) {
        public TraceHop {
            artifactId = artifactId == null ? "" : artifactId;
            sourceLocation = sourceLocation == null ? "" : sourceLocation;
            linkType = linkType == null ? "" : linkType;
            linkReason = linkReason == null ? "" : linkReason;
        }
    }

    private List<String> freshnessDiagnostics() {
        if ("CURRENT".equals(freshness) || "NOT_INDEXED".equals(freshness)) {
            return List.of();
        }
        return List.of(new RetrievalFailureDiagnosticService().staleGeneration(freshness).code());
    }

    // ============================================================
    // Feature 050: `traverse` — configurable BFS for N shortest paths
    // ============================================================

    // Feature 074: default depth raised 5→8 (matches the flow engine default) so a default
    // traverse reaches the typical action→bean→service→dao→class→statement→table chain (~6 hops),
    // and cap raised 10→20 so a caller can traverse as deep as trace_path's findPath (depth 20).
    // Results stay bounded by maxPaths (default 15, cap 20); depth only bounds search reach.
    public static final int TRAVERSE_DEFAULT_MAX_DEPTH = 8;
    public static final int TRAVERSE_MAX_DEPTH_CAP = 20;
    public static final int TRAVERSE_DEFAULT_MAX_PATHS = 15;
    public static final int TRAVERSE_MAX_PATHS_CAP = 20;

    public TraverseResult traverse(TraverseQuery query) {
        return readVerified(() -> traverseVerified(query));
    }

    private TraverseResult traverseVerified(TraverseQuery query) {
        // Feature 182: the public traverse() delegates to the shared helper and discards the pinned
        // snapshot. The served TraverseResult contract is byte-identical to the prior implementation.
        return traverseWithSnapshot(query).result();
    }

    /**
     * Feature 182 (R1 must-fix #1) — runs the SAME target-mode BFS as {@link #traverse(TraverseQuery)}
     * but additionally returns the EXACT {@link GraphSnapshot} instance the BFS walked, so the
     * {@code explain_related} formatter can re-derive each hop's merged {@link Link} (via
     * {@code snapshot.linksFrom}) and run its {@code snapshot.exists(...)} endpoint checks against ONE
     * generation-pinned snapshot — never a second {@code graphSnapshotStore.load(...)} (which would
     * double-parse and race a concurrent reindex). When a freshness/invalid short-circuit fires, no
     * snapshot is loaded and {@link TraverseWithSnapshot#snapshot()} is {@code null}; the result is
     * IDENTICAL to {@code traverse(query)}.
     */
    public TraverseWithSnapshot traverseWithSnapshot(TraverseQuery query) {
        return readVerified(() -> traverseWithSnapshotVerified(query));
    }

    private TraverseWithSnapshot traverseWithSnapshotVerified(TraverseQuery query) {
        return traverseReadModel().traverseWithSnapshot(query);
    }

    /**
     * Feature 326 — built ONCE, lazily, exactly as {@code agentSearchReadModel()} is, and for the
     * same reason: this class still has four telescoping constructors plus post-construction
     * {@code with*} injectors, and collapsing those is stage (c)'s job. Racing threads may build two
     * read models; the type holds no mutable state of its own, so that is harmless.
     *
     * <p>The {@code volatile} matters. Without it a second thread could observe a non-null reference
     * to a partially constructed object (JLS 17.5 covers final fields, not safe publication of the
     * holder), and this is a read path a concurrent agent session reaches.
     */
    private TraverseReadModel traverseReadModel() {
        TraverseReadModel local = traverseReadModel;
        if (local == null) {
            local = new TraverseReadModel(new TraverseCallbacks());
            traverseReadModel = local;
        }
        return local;
    }

    /**
     * Feature 326 — this service's side of {@link TraverseReadModel.ServiceCallbacks}.
     *
     * <p>Every operation reads through to the member that stayed behind, so the read model sees LIVE
     * state rather than a snapshot taken when it was built. That is load-bearing for
     * {@code traceNodeBudget()}, which the public {@code withTraceNodeBudget(int)} setter mutates
     * after construction.
     */
    private final class TraverseCallbacks implements TraverseReadModel.ServiceCallbacks {

        @Override
        public boolean isWired() {
            return RetrievalService.this.isWired();
        }

        @Override
        public RetrievalStatus status() {
            return RetrievalService.this.status();
        }

        @Override
        public String freshness() {
            return RetrievalService.this.freshness;
        }

        @Override
        public List<String> freshnessDiagnostics() {
            return RetrievalService.this.freshnessDiagnostics();
        }

        @Override
        public boolean driftDetectedOnLoad() {
            return RetrievalService.this.driftDetectedOnLoad;
        }

        @Override
        public GraphSnapshot loadGraphSnapshot() {
            // FR-013: the DIRECT load. Not resolveActiveSnapshot() — that swallows failures into
            // null and would silently skip whyNot classification.
            return graphSnapshotStore.load(IndexingCoordinator.graphSnapshotPath(projectRoot));
        }

        @Override
        public int traceNodeBudget() {
            // FR-010: read on every call, never captured. The field is mutable via
            // withTraceNodeBudget(int).
            return RetrievalService.this.traceNodeBudget;
        }

        @Override
        public Optional<Artifact> artifactById(String artifactId) {
            return artifactSearch.getById(artifactId);
        }

        @Override
        public LinkFieldProjection linkFieldProjection() {
            return RetrievalService.this.linkFieldProjection();
        }
    }

    /**
     * Feature 529: the served-field projection of this service's walker, so {@code traverse} and
     * {@code explain_related} serve the same fields {@code impact} does from one declaration.
     */
    public LinkFieldProjection linkFieldProjection() {
        return graphTraversal == null ? LinkFieldProjection.NONE : graphTraversal.linkFieldProjection();
    }

    /**
     * Feature 328 — the stored-index load path. Lazily built and cached like
     * {@link #impactReadModel()}; the adapter below is an inner class, so it always reads and writes
     * the LIVE fields rather than a copy taken when the loader was built.
     */
    /**
     * Feature 329 — the query_graph validation/clamp/diagnostic shell. Lazily built and CACHED, which
     * is load-bearing rather than stylistic: the adapter below reads {@code edgeTypeRegistry} and
     * {@code declaredArtifactKinds} on every call, and the two mutability guards can only tell a
     * per-call read from a construction capture because the same instance is reused across calls. If
     * this is ever changed to construct per call, delete those guards rather than leave them green.
     */
    private GraphQueryReadModel graphQueryReadModel() {
        GraphQueryReadModel local = graphQueryReadModel;
        if (local == null) {
            local = new GraphQueryReadModel(new GraphQueryCallbacks());
            graphQueryReadModel = local;
        }
        return local;
    }

    /**
     * Feature 329 — the adapter behind {@link GraphQueryReadModel.ServiceCallbacks}.
     *
     * <p>Getters-only; this surface writes nothing. The two vocabulary reads deliberately reach
     * through to the LIVE fields on every call rather than being copied into the collaborator.
     */
    private final class GraphQueryCallbacks implements GraphQueryReadModel.ServiceCallbacks {

        @Override
        public boolean isWired() {
            return RetrievalService.this.isWired();
        }

        @Override
        public RetrievalStatus status() {
            return RetrievalService.this.status();
        }

        @Override
        public io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry edgeTypeRegistry() {
            // Per call. withEdgeTypeRegistry(...) can swap this between two queryGraph calls.
            return RetrievalService.this.edgeTypeRegistry;
        }

        @Override
        public Set<String> declaredArtifactKinds() {
            // Per call. withDeclaredArtifactKinds(...) assigns a fresh Set.copyOf, so a captured
            // reference would go silently STALE rather than tear.
            return RetrievalService.this.declaredArtifactKinds;
        }

        @Override
        public GraphSnapshot loadGraphSnapshot() {
            // The DIRECT load, not resolveActiveSnapshot() — that swallows failures into null and
            // would stop arm 7 ever producing "Graph snapshot is missing or unreadable."
            return graphSnapshotStore.load(IndexingCoordinator.graphSnapshotPath(projectRoot));
        }
    }

    private StoredIndexLoader storedIndexLoader() {
        StoredIndexLoader local = storedIndexLoader;
        if (local == null) {
            local = new StoredIndexLoader(new StoredIndexHooks());
            storedIndexLoader = local;
        }
        return local;
    }

    /**
     * Feature 328 — the adapter behind {@link StoredIndexLoader.ServiceHooks}.
     *
     * <p>The first six operations read; the last three <b>write</b>, which is what makes this seam
     * different from the traverse and impact ones. Each write is a named operation rather than a
     * setter pair reached through package access, because the whole point of feature 328 is that a
     * broken write-back must be visible — and it is, at
     * {@code LoadStoredIndexDriftSetObserverTest} and {@code LoadStoredIndexDriftClearObserverTest}.
     */
    private final class StoredIndexHooks implements StoredIndexLoader.ServiceHooks {

        @Override
        public boolean collaboratorsPresent() {
            return artifactSearch != null && graphSnapshotStore != null && manifestStore != null;
        }

        @Override
        public Optional<IndexingManifest> loadManifest(Path manifestPath) {
            return manifestStore.load(manifestPath);
        }

        @Override
        public Optional<String> currentLuceneGenerationId() {
            return artifactSearch.currentGenerationId();
        }

        @Override
        public GraphSnapshot loadGraphSnapshot(Path snapshotPath) {
            return graphSnapshotStore.load(snapshotPath);
        }

        @Override
        public Diagnostic diagnostic(String code, DiagnosticSeverity severity, String message,
                String generationId) {
            return RetrievalService.this.diagnostic(code, severity, message, generationId);
        }

        @Override
        public RetrievalStatus status() {
            return RetrievalService.this.status();
        }

        @Override
        public void openLuceneIndex(Path workspace) {
            RetrievalService.this.adoptProfileTokenizationMode(workspace);
            if (GenerationPublication.hasReceipt(workspace.getParent())) {
                artifactSearch.loadLive(workspace);
            } else {
                artifactSearch.load(workspace);
            }
        }

        @Override
        public void recordGenerationDrift(String snapshotGenerationId) {
            RetrievalService.this.driftDetectedOnLoad = true;
            RetrievalService.this.loadedGraphGenerationId = snapshotGenerationId;
        }

        @Override
        public void clearGenerationDrift() {
            RetrievalService.this.driftDetectedOnLoad = false;
            RetrievalService.this.loadedGraphGenerationId = null;
        }
    }

    /**
     * Feature 327 — the lazy impact read model, mirroring {@code traverseReadModel()}.
     */
    private ImpactReadModel impactReadModel() {
        ImpactReadModel local = impactReadModel;
        if (local == null) {
            local = new ImpactReadModel(graphTraversal, uncertaintyReadModel, new ImpactCallbacks());
            impactReadModel = local;
        }
        return local;
    }

    /**
     * Feature 327 — the adapter behind {@link ImpactReadModel.ServiceCallbacks}.
     *
     * <p>Every operation reads through to the member that stayed behind, so the read model sees LIVE
     * state rather than a snapshot taken when it was built. That is load-bearing for TWO operations
     * here, not one: {@code traceNodeBudget()} (as on the traverse seam) and
     * {@code declaredArtifactKinds()}, which {@code withDeclaredArtifactKinds(Set)} mutates after
     * construction and which feeds the impact comparator's kind tier.
     */
    private final class ImpactCallbacks implements ImpactReadModel.ServiceCallbacks {

        @Override
        public boolean isWired() {
            return RetrievalService.this.isWired();
        }

        @Override
        public RetrievalStatus status() {
            return RetrievalService.this.status();
        }

        @Override
        public Diagnostic diagnostic(String code, DiagnosticSeverity severity, String message,
                String generationId) {
            return RetrievalService.this.diagnostic(code, severity, message, generationId);
        }

        @Override
        public GenerationFreshnessState impactFreshness(RetrievalStatus status) {
            return RetrievalService.this.impactFreshness(status);
        }

        @Override
        public String originLabel(String artifactId) {
            return RetrievalService.this.originLabel(artifactId);
        }

        @Override
        public GraphSnapshot loadGraphSnapshot() {
            // FR-011: the DIRECT load. Not resolveActiveSnapshot() — that null-guards, probes
            // Files.exists and swallows RuntimeException into null, which would stop impact's own
            // catch arm from ever producing its STALE degradation.
            return graphSnapshotStore.load(IndexingCoordinator.graphSnapshotPath(projectRoot));
        }

        @Override
        public boolean snapshotIsStale(GraphSnapshot snapshot) {
            return RetrievalService.this.snapshotIsStale(snapshot);
        }

        @Override
        public DatabaseTableReferenceResolver.Resolution resolveTableReference(String artifactId,
                int maxResults, String generationId) {
            return RetrievalService.this.resolveTableReference(artifactId, maxResults, generationId);
        }

        @Override
        public boolean artifactExists(GraphSnapshot snapshot, String artifactId) {
            return RetrievalService.this.artifactExists(snapshot, artifactId);
        }

        @Override
        public int traceNodeBudget() {
            // Read per call, never captured: withTraceNodeBudget(int) mutates this after construction.
            return RetrievalService.this.traceNodeBudget;
        }

        @Override
        public Set<String> declaredArtifactKinds() {
            // Read per call, never captured: withDeclaredArtifactKinds(Set) mutates this after
            // construction and it feeds the impact comparator's secondary kind tier.
            return RetrievalService.this.declaredArtifactKinds;
        }

        @Override
        public Optional<Artifact> artifactById(String artifactId) {
            return artifactSearch.getById(artifactId);
        }

        @Override
        public Path projectRoot() {
            return projectRoot;
        }

        @Override
        public Path workspace() {
            return IndexingCoordinator.workspacePath(projectRoot);
        }

        @Override
        public ProcessLauncher processLauncher() {
            ProcessLauncher local = impactProcessLauncher;
            return local == null ? ProcessLauncher.system() : local;
        }
    }


    /**
     * Feature 182 — the {@link #traverse(TraverseQuery)} result paired with the EXACT
     * generation-pinned {@link GraphSnapshot} the BFS walked ({@code null} when a freshness/invalid
     * short-circuit returned before a snapshot was loaded).
     */
    public record TraverseWithSnapshot(TraverseResult result, GraphSnapshot snapshot) {}

    public enum TraverseDirection { FORWARD, REVERSE, BOTH }

    public record TraverseQuery(
            String fromArtifactId,
            String toArtifactId,
            int maxDepth,
            int maxPaths,
            Set<String> linkTypeFilter,
            TraverseDirection direction,
            // Feature 287: opt-in to the `lexical.` cross-tier link tier (resolves_config_key/binds_class)
            // in path enumeration. Default false (OFF) ⇒ traverse stays byte-identical to the pre-feature
            // build even once the tier is materialized in the graph. A `linkTypeFilter` that explicitly
            // names a `lexical.*` type stays eligible regardless of this flag (scoped opt-in symmetry).
            boolean includeLexical
    ) {
        // Feature 287: back-compatible 6-arg constructor (the prior canonical signature) — includeLexical
        // defaults to false so existing positional call sites compile and behave unchanged.
        public TraverseQuery(String fromArtifactId, String toArtifactId, int maxDepth, int maxPaths,
                Set<String> linkTypeFilter, TraverseDirection direction) {
            this(fromArtifactId, toArtifactId, maxDepth, maxPaths, linkTypeFilter, direction, false);
        }

        public static TraverseQuery defaults() {
            return new TraverseQuery(null, null, TRAVERSE_DEFAULT_MAX_DEPTH,
                    TRAVERSE_DEFAULT_MAX_PATHS, Set.of(), TraverseDirection.FORWARD, false);
        }
    }

    public record TraverseResult(
            String freshness,
            List<TraversePath> paths,
            boolean truncated,
            List<String> diagnostics,
            // Feature 254: additive nullable why-not block, populated ONCE in traverseWithSnapshot on an
            // empty snapshot-bearing result (FR-001). null whenever paths are non-empty or no snapshot was
            // pinned.
            io.effective.retrieval.core.runtime.explain.TraverseWhyNot whyNot,
            // CG2 (Feature 274, D5/D6): the REVERSE caller-union per-caller carriers. The caller set is a
            // SET of callers (not a path), so confidence + via provenance are per-caller-artifact MAPS
            // (NOT a per-path list — a path-parallel list would order-correlate and false-green US1
            // AC4/AC5). callerConfidences: artifactId -> exact Confidence (pure-indirect = INFERRED,
            // direct = stored, dual-path = direct-wins, FR-010). callerVia: artifactId -> "overrides"/
            // "calls" (the reach provenance, D6). Both additive/last-position; empty for non-union traverse
            // (FORWARD / discovery / target-mode), so non-union payloads stay byte-identical.
            Map<String, Confidence> callerConfidences,
            Map<String, String> callerVia,
            // Feature 339 (FR-006): the requested linkTypeFilter, carried so the completeness block can
            // report the posture of the types this walk COULD traverse. It is on the result rather than a
            // renderer parameter because the MCP payload lambda receives only the result — the request is
            // not in scope there, and passing "all types" instead would report OPEN for a walk actually
            // scoped to CLOSED relations, which is a wrong posture rather than a missing one.
            // Empty means unrestricted.
            Set<String> linkTypeFilter
    ) {
        // Back-compat 4-arg constructor so existing construction sites compile unchanged with whyNot=null.
        public TraverseResult(String freshness, List<TraversePath> paths, boolean truncated,
                              List<String> diagnostics) {
            this(freshness, paths, truncated, diagnostics, null);
        }

        // Back-compat 5-arg constructor (Feature 254 sites) — CG2 maps default empty.
        public TraverseResult(String freshness, List<TraversePath> paths, boolean truncated,
                              List<String> diagnostics,
                              io.effective.retrieval.core.runtime.explain.TraverseWhyNot whyNot) {
            this(freshness, paths, truncated, diagnostics, whyNot, Map.of(), Map.of(), Set.of());
        }

        /** Back-compat: no link-type filter recorded ⇒ unrestricted (all registered types). */
        public TraverseResult(String freshness, List<TraversePath> paths, boolean truncated,
                List<String> diagnostics, io.effective.retrieval.core.runtime.explain.TraverseWhyNot whyNot,
                Map<String, Confidence> callerConfidences, Map<String, String> callerVia) {
            this(freshness, paths, truncated, diagnostics, whyNot, callerConfidences, callerVia, Set.of());
        }

        public TraverseResult {
            paths = List.copyOf(paths == null ? List.of() : paths);
            diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
            callerConfidences = Map.copyOf(callerConfidences == null ? Map.of() : callerConfidences);
            callerVia = Map.copyOf(callerVia == null ? Map.of() : callerVia);
            linkTypeFilter = Set.copyOf(linkTypeFilter == null ? Set.of() : linkTypeFilter);
        }
    }

    public record TraversePath(
            List<String> artifactIds,
            List<String> linkTypes,
            int hopCount,
            double totalConfidence,
            // Feature 176 (Option A): per-node source locations (parallel to artifactIds) and
            // per-edge link reasons (parallel to linkTypes), absorbing trace_path's per-hop
            // evidence. Empty for discovery-mode traverse → Rule-1 compacted away → zero drift.
            List<String> sourceLocations,
            List<String> linkReasons,
            // Feature 490 (R6): per-edge site kinds, parallel to linkTypes ([] for an edge without sites),
            // or null when no edge of the path carries sites, so every other path stays byte-identical.
            List<List<String>> linkSites,
            // Feature 529: per-edge served link fields, parallel to linkTypes ({} for an edge without any), or null
            // when no edge of the path has any, so every other path stays byte-identical.
            List<Map<String, Object>> linkFields,
            // Feature 530: the links the walk crossed, parallel to linkTypes, in walk order (a reverse step's link points
            // from the next node to this one). Never served; explain_related builds each proof hop from it.
            List<Link> crossedLinks
    ) {
        /** Feature 530: back-compat 8-arg constructor (the prior canonical signature); no crossed links. */
        public TraversePath(List<String> artifactIds, List<String> linkTypes, int hopCount, double totalConfidence,
                            List<String> sourceLocations, List<String> linkReasons, List<List<String>> linkSites,
                            List<Map<String, Object>> linkFields) {
            this(artifactIds, linkTypes, hopCount, totalConfidence, sourceLocations, linkReasons, linkSites, linkFields,
                    List.of());
        }

        /** Feature 529: back-compat 7-arg constructor (the prior canonical signature); no served link fields. */
        public TraversePath(List<String> artifactIds, List<String> linkTypes, int hopCount, double totalConfidence,
                            List<String> sourceLocations, List<String> linkReasons, List<List<String>> linkSites) {
            this(artifactIds, linkTypes, hopCount, totalConfidence, sourceLocations, linkReasons, linkSites, null);
        }

        // Back-compat 4-arg constructor so existing construction sites still compile; new
        // evidence lists default to empty (discovery mode never populates them).
        public TraversePath(List<String> artifactIds, List<String> linkTypes,
                            int hopCount, double totalConfidence) {
            this(artifactIds, linkTypes, hopCount, totalConfidence, List.of(), List.of());
        }

        /** Feature 490: back-compat 6-arg constructor (the prior canonical signature); no link sites. */
        public TraversePath(List<String> artifactIds, List<String> linkTypes, int hopCount,
                            double totalConfidence, List<String> sourceLocations, List<String> linkReasons) {
            this(artifactIds, linkTypes, hopCount, totalConfidence, sourceLocations, linkReasons, null);
        }

        public TraversePath {
            artifactIds = List.copyOf(artifactIds == null ? List.of() : artifactIds);
            linkTypes = List.copyOf(linkTypes == null ? List.of() : linkTypes);
            sourceLocations = List.copyOf(sourceLocations == null ? List.of() : sourceLocations);
            linkReasons = List.copyOf(linkReasons == null ? List.of() : linkReasons);
            linkSites = linkSites == null ? null : linkSites.stream().map(List::copyOf).toList();
            linkFields = linkFields == null ? null : linkFields.stream()
                    .map(edge -> java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(edge)))
                    .toList();
            crossedLinks = List.copyOf(crossedLinks == null ? List.of() : crossedLinks);
        }
    }
    // ============================================================
    // Feature 204: `query_graph` — bounded, closed-vocabulary typed graph query
    // ============================================================


    /** Tri-state traversal direction for {@code query_graph}. */
    public enum Direction { OUTGOING, INCOMING, BOTH }

    /** Aggregation modes for {@code query_graph} (cluster group-by is rejected by NAME at parse time). */
    public enum GroupBy { KIND, EDGE_TYPE }

    /**
     * Feature 204 (E2) — a normalized {@code query_graph} request. {@code fromArtifactId} is nullable
     * ONLY when {@code groupBy != null} (whole-graph aggregation). {@code edgeTypes} empty = all declared
     * edge types. {@code where} is equality-only with keys ⊆ {kind, module}. Bounds are clamped to the
     * ceilings by {@link #queryGraph}.
     */
    public record GraphQueryRequest(
            String fromArtifactId,
            Set<String> edgeTypes,
            Direction direction,
            int maxDepth,
            Map<String, String> where,
            GroupBy groupBy,
            int limit,
            int budget
    ) {
        public GraphQueryRequest {
            edgeTypes = edgeTypes == null ? Set.of() : Set.copyOf(edgeTypes);
            direction = direction == null ? Direction.OUTGOING : direction;
            where = where == null ? Map.of() : Map.copyOf(where);
        }
    }

    /**
     * Feature 204 (E3) — a {@code query_graph} result. Two mutually-exclusive shapes behind one record:
     * groupBy null ⇒ node-set ({@code nodes} populated, {@code buckets} empty); groupBy set ⇒ aggregation
     * ({@code buckets} populated, {@code nodes} empty). All bounds are reported in {@code diagnostics}
     * ({@code graph_query.*}) and {@code expansionCount} / {@code truncated}.
     */
    public record GraphQueryResult(
            String freshness,
            List<GraphNodeRef> nodes,
            List<AggregationBucket> buckets,
            int expansionCount,
            boolean truncated,
            List<Diagnostic> diagnostics
    ) {
        public GraphQueryResult {
            nodes = List.copyOf(nodes == null ? List.of() : nodes);
            buckets = List.copyOf(buckets == null ? List.of() : buckets);
            diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
        }
    }

    /** A reachable node in a {@code query_graph} node-set, carrying its existing evidence (FR-015/RC-002). */
    public record GraphNodeRef(String artifactId, String kind, String module, int depth, String sourceLocation) {}

    /** One {@code query_graph} aggregation bucket (kind name or edge type → count). */
    public record AggregationBucket(String key, long count) {}

    /**
     * Feature 204 (T012/T013/T016) — the bounded, closed-vocabulary {@code query_graph} entry point.
     * Validates the closed vocabulary against the injected registries (the SINGLE vocabulary-validation
     * home, so the service-direct gate exercises the SAME rejection paths the MCP tool does), clamps the
     * three numeric bounds emitting {@code graph_query.clamped} per clamped param, delegates to
     * {@link GraphQueryEngine}, and emits {@code graph_query.no_results} (echoing the query) on a bounded
     * empty set. Never throws; unbound/not-indexed returns a NOT_INDEXED result with
     * {@code graph_query.not_indexed} (the facade rewrites it to the binding verdict).
     *
     * <p>Vocabulary rejections (edge type / kind / selector) surface as a single ERROR diagnostic carrying
     * the {@code graph_query.*} reject code; the MCP tool/facade lifts these into the
     * {@code invalid_parameters} envelope so the whole rejection surface is uniform (D4).
     */
    public GraphQueryResult queryGraph(GraphQueryRequest request) {
        return readVerified(() -> queryGraphVerified(request));
    }

    private GraphQueryResult queryGraphVerified(GraphQueryRequest request) {
        return graphQueryReadModel().queryGraph(request);
    }
}
