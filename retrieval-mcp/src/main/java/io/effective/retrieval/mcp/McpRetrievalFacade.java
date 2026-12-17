package io.effective.retrieval.mcp;

import io.effective.retrieval.core.api.contract.RetrievalEnvelope;
import io.effective.retrieval.core.api.contract.GenerationInfo;
import io.effective.retrieval.core.api.contract.TruncationInfo;
import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.PageInfo;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.FlowExplanationQuery;
import io.effective.retrieval.core.api.model.FlowExplanationResult;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.ResponseConfidenceCalculator;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.api.model.cluster.ClusterPacket;
import io.effective.retrieval.core.api.model.structure.ArtifactStructure;
import io.effective.retrieval.core.runtime.cluster.ClusterForArtifactRequest;
import io.effective.retrieval.core.runtime.cluster.DescribeClusterRequest;
import io.effective.retrieval.core.runtime.cluster.ListClustersRequest;
import io.effective.retrieval.core.runtime.structure.StructureRequest;
import io.effective.retrieval.core.runtime.index.AsyncIndexJobState;
import io.effective.retrieval.core.runtime.index.IndexAttemptFailure;
import io.effective.retrieval.core.runtime.index.AsyncIndexState;
import io.effective.retrieval.core.runtime.index.AsyncIndexingCoordinator;
import io.effective.retrieval.core.runtime.index.CoverageVerdictEvaluator;
import io.effective.retrieval.core.runtime.index.AsyncIndexJobStore;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.GenerationPublication;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.index.ManifestFreshnessProbe;
import io.effective.retrieval.core.runtime.index.ManifestStatusReader;
import io.effective.retrieval.core.runtime.index.IndexWriterLock;
import io.effective.retrieval.core.runtime.index.ProjectRootGuard;
import io.effective.retrieval.core.runtime.explain.ExplainRelatedFormatter;
import io.effective.retrieval.core.runtime.explain.ExplainRelatedRequest;
import io.effective.retrieval.core.runtime.explain.ProofTrace;
import io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

public class McpRetrievalFacade {
    /**
     * Feature 383 (FR-007): JUL, whose default sink is stderr. Never {@code System.out} — this
     * server speaks JSON-RPC over stdio and one unframed line breaks the transport.
     */
    private static final java.util.logging.Logger LOG =
            java.util.logging.Logger.getLogger(McpRetrievalFacade.class.getName());

    private final RetrievalService service;
    private final RetrievalRuntimeFactory runtimeFactory;
    private final AsyncIndexingCoordinator asyncCoordinator;
    // Feature 532 (plan D1): where a reindex runs. IN_PROCESS unless production wiring chose CHILD.
    private final io.effective.retrieval.mcp.index.IndexExecution indexExecution;
    private final io.effective.retrieval.mcp.index.ChildIndexLauncher childLauncher;
    /** Feature 532 test seam (T019, T021): runs after a child's exit is classified, before the server's load. */
    volatile Runnable afterChildExitObserverForTest;
    // Feature 104 US1: stateless reader of the ACTIVE on-disk index-manifest generation — the same
    // source search/cluster read — so index_status reports the active generation, not the stale
    // in-memory async-job generation.
    private final IndexingManifestStore manifestStore = new IndexingManifestStore();
    // Feature 107 (FR-005/FR-008): the SHARED manifest-derived-status reader. Both this facade and the CLI
    // facade delegate index_status/switch_project status building to it, so the two surfaces report
    // identical generation/freshness/diagnostics/summary for the same on-disk manifest (MCP/CLI parity).
    private final ManifestStatusReader statusReader = new ManifestStatusReader();
    /**
     * Feature 383: the bound-project cache — CAPACITY-BOUNDED, and it releases what it evicts.
     *
     * <p>This was {@code new ConcurrentHashMap<>()}, written from sixteen call sites and never
     * read for eviction. Benchmark run {@code full-001} recorded 41 MCP server deaths across 1,159
     * binds (3.5%), and a two-arm experiment attributed every one: distinct binds retained ~1 GB
     * each and released nothing, while repeat binds of one project cost nothing. No heap setting
     * made it safe — 4 GB survived 4 distinct camel-scale binds, 8 GB survived 8, 16 GB survived
     * 15, strictly linear — so a larger heap only moved the cliff.
     *
     * <p>The cache stays because it earns its place: arm B measured a rebind falling from 286 ms to
     * 4 ms. Only its size is the defect.
     *
     * <p>Built lazily on first use so {@link #setBoundProjectCapacityForTest(int)} can seat a
     * deterministic capacity before any bind, instead of tests depending on the heap they run under.
     */
    private volatile BoundProjectServiceCache boundServices;

    /** Test seam: an explicit capacity, or {@code 0} to derive one from the heap (production). */
    private volatile int boundProjectCapacityOverrideForTest;

    /**
     * Feature 383 (FR-003): roots with an index job in flight, which must not be evicted underneath
     * it. NORMALIZED, matching the cache's own key discipline — compared raw, a project mid-index
     * silently becomes evictable and nothing shows it until the cache fills.
     *
     * <p>This set exists rather than asking {@link AsyncIndexingCoordinator#status(Path)} so that
     * the cache monitor is never coupled to the coordinator's: membership here takes no monitor at
     * all, so no ordering between the two can arise or be broken by a later change.
     *
     * <p><b>Correction.</b> An earlier version of this note claimed calling {@code status()} would
     * deadlock outright, because {@code runJob} holds the coordinator monitor while calling back
     * into {@link #runIndex}. That is false: {@code AsyncIndexingCoordinator.runJob} is NOT
     * {@code synchronized}, and takes the monitor only in two narrow blocks either side of
     * {@code runner.run(...)}. No cycle exists today. The design stands on avoiding the coupling,
     * not on a deadlock that was never there.
     */
    private final java.util.Set<Path> indexingRoots = ConcurrentHashMap.newKeySet();
    // Feature 107 (FR-001/FR-004): seams overridable in tests. autoBindEnv resolves
    // EFFECTIVE_RETRIEVAL_ROOT; autoBindCandidates supplies the resolvable on-disk projects when the env
    // var is unset (default: the single CLI-style working-directory root). Production uses the real env +
    // working directory; tests inject deterministic values without mutating process env.
    private java.util.function.Supplier<String> autoBindEnv =
            () -> System.getenv("EFFECTIVE_RETRIEVAL_ROOT");
    private java.util.function.Supplier<List<Path>> autoBindCandidates =
            () -> defaultWorkingDirCandidate();
    // Guards the unbound→bound transition so concurrent first reads cannot tear the binding or
    // double-load (FR-003 thread-safety).
    private final Object bindLock = new Object();
    private volatile RetrievalService activeService;
    private volatile Path activeProjectRoot;

    public McpRetrievalFacade(RetrievalService service) {
        this(service, null, null, io.effective.retrieval.mcp.index.IndexExecution.IN_PROCESS, null);
    }

    private McpRetrievalFacade(
            RetrievalService service,
            RetrievalRuntimeFactory runtimeFactory,
            AsyncIndexingCoordinator asyncCoordinator,
            io.effective.retrieval.mcp.index.IndexExecution indexExecution,
            io.effective.retrieval.mcp.index.ChildIndexLauncher childLauncher
    ) {
        this.service = Objects.requireNonNull(service, "service");
        this.runtimeFactory = runtimeFactory;
        this.asyncCoordinator = asyncCoordinator;
        this.indexExecution = Objects.requireNonNull(indexExecution, "indexExecution");
        if (indexExecution == io.effective.retrieval.mcp.index.IndexExecution.CHILD && childLauncher == null) {
            throw new IllegalArgumentException("CHILD execution needs a launcher");
        }
        this.childLauncher = childLauncher;
    }

    public static McpRetrievalFacade withRuntimeFactory(RetrievalRuntimeFactory runtimeFactory) {
        return withRuntimeFactory(runtimeFactory, runtimeFactory.indexFreshnessProbe());
    }

    /**
     * Feature 532 (plan D1): the production builder. {@code CHILD} runs every reindex in a child JVM sized and
     * budgeted by {@code isolation}; {@code IN_PROCESS} is exactly {@link #withRuntimeFactory(RetrievalRuntimeFactory)}.
     */
    public static McpRetrievalFacade withRuntimeFactory(RetrievalRuntimeFactory runtimeFactory,
            io.effective.retrieval.mcp.index.IndexIsolationConfig isolation) {
        Objects.requireNonNull(isolation, "isolation");
        if (isolation.execution() == io.effective.retrieval.mcp.index.IndexExecution.IN_PROCESS) {
            return withRuntimeFactory(runtimeFactory);
        }
        return withRuntimeFactory(runtimeFactory, runtimeFactory.indexFreshnessProbe(),
                io.effective.retrieval.mcp.index.IndexExecution.CHILD,
                io.effective.retrieval.mcp.index.ChildIndexLauncher.production(isolation));
    }

    /** Feature 532 test seam: child mode with a caller-built launcher (fixture mains, short budgets). */
    static McpRetrievalFacade withChildLauncher(RetrievalRuntimeFactory runtimeFactory,
            io.effective.retrieval.mcp.index.ChildIndexLauncher launcher) {
        return withRuntimeFactory(runtimeFactory, runtimeFactory.indexFreshnessProbe(),
                io.effective.retrieval.mcp.index.IndexExecution.CHILD, Objects.requireNonNull(launcher, "launcher"));
    }

    /** Feature 532: which execution this facade's reindex uses (the wiring test reads it). */
    io.effective.retrieval.mcp.index.IndexExecution indexExecution() {
        return indexExecution;
    }

    /**
     * Feature 248 (FR-013 / H-1): the ONLY production coordinator construction site. Wires the REAL
     * {@link ManifestFreshnessProbe} (the {@link ManifestStatusReader}-backed probe) into the
     * {@link AsyncIndexingCoordinator} so a persisted STALE_LOCK / dead-RUNNING auto-recovers to a PERSISTED
     * REUSED (sticky) in production — not just read-recovered in the facade-local mirror (which would flap).
     * The {@code probe} seam lets tests build a facade whose coordinator has NO probe ({@code NONE}) to
     * exercise the defensive facade-local STALE_LOCK mirror (C8/C9/C10).
     */
    static McpRetrievalFacade withRuntimeFactory(RetrievalRuntimeFactory runtimeFactory,
            ManifestFreshnessProbe manifestFreshnessProbe) {
        return withRuntimeFactory(runtimeFactory, manifestFreshnessProbe,
                io.effective.retrieval.mcp.index.IndexExecution.IN_PROCESS, null);
    }

    private static McpRetrievalFacade withRuntimeFactory(RetrievalRuntimeFactory runtimeFactory,
            ManifestFreshnessProbe manifestFreshnessProbe, io.effective.retrieval.mcp.index.IndexExecution execution,
            io.effective.retrieval.mcp.index.ChildIndexLauncher launcher) {
        Objects.requireNonNull(runtimeFactory, "runtimeFactory");
        McpRetrievalFacade[] holder = new McpRetrievalFacade[1];
        AsyncIndexingCoordinator coordinator = new AsyncIndexingCoordinator(
                new AsyncIndexJobStore(),
                new IndexWriterLock(),
                (root, force, owner) -> holder[0].runIndex(root, force, owner),
                Clock.systemUTC(),
                1,
                manifestFreshnessProbe);
        // Feature 339: seed the unbound placeholder service with the registry too. Without it, an
        // assemble_related_context call made before auto-bind resolves a project returns a packet whose
        // completeness block omits its posture — and that is the not-indexed empty case, i.e. exactly the
        // response the block exists to explain.
        McpRetrievalFacade facade = new McpRetrievalFacade(
                new RetrievalService().withEdgeTypeRegistry(
                        runtimeFactory == null ? null : runtimeFactory.edgeTypeRegistry()),
                runtimeFactory, coordinator, execution, launcher);
        holder[0] = facade;
        return facade;
    }

    public RetrievalStatus indexProject(Path projectRoot) {
        return indexProject(projectRoot, false, 300);
    }

    /**
     * Feature 442 (FR-003): the active binding's served generation, for the call trace. Binds nothing, loads
     * nothing, reads no file. The root is read FIRST: every bind path writes the service before the root, so
     * a reader that sees the root also sees its service.
     */
    public McpToolGateway.ServedGeneration servedGeneration() {
        Path root = activeProjectRoot;
        if (root == null) {
            return McpToolGateway.ServedGeneration.UNBOUND;
        }
        RetrievalService bound = activeService;
        return new McpToolGateway.ServedGeneration(true, bound == null ? null : bound.servedGenerationId());
    }

    public RetrievalStatus indexProject(Path projectRoot, boolean force, int freshnessTtlSeconds) {
        Path root = projectRoot.toAbsolutePath().normalize();
        // Feature 194 (FR-001..006): the project-root create-guard runs synchronously BEFORE the
        // sync-ctor branch AND before asyncCoordinator.submit (which does tryAcquire + store.save), so
        // a refused reindex returns a structured FAILED status with ZERO disk/job-store residue — a
        // subsequent inspect reports NOT_INDEXED (the 174 INCOMPATIBLE sync-return precedent).
        ProjectRootGuard.Verdict verdict = ProjectRootGuard.evaluate(root, force);
        if (verdict instanceof ProjectRootGuard.Refusal refusal) {
            return new RetrievalStatus(null, null, "FAILED", List.of(refusal.diagnostic()));
        }
        List<Diagnostic> guardWarnings = ((ProjectRootGuard.Proceed) verdict).warnings();
        if (asyncCoordinator == null) {
            // Sync-ctor mode (embedded/test wiring): pre-existing behavior — the non-forced service
            // call — is unchanged (plan-critique IP-2); guard WARNs ride the direct return path.
            return withGuardWarnings(service.indexProject(projectRoot), guardWarnings);
        }
        AsyncIndexJobState state = asyncCoordinator.submit(root, force, freshnessTtlSeconds);
        if (state.state() == AsyncIndexState.NOT_INDEXED || state.state() == AsyncIndexState.INCOMPATIBLE) {
            return toStatus(state);
        }
        RetrievalService selected = bindActiveService(root);
        if ((state.state() == AsyncIndexState.RUNNING || state.state() == AsyncIndexState.ACCEPTED)
                && GenerationPublication.inspect(root).incomplete()) {
            return withGuardWarnings(inProgressStatus(state, root), guardWarnings);
        }
        if (hasStoredGeneration(state)) {
            RetrievalStatus loaded = selected.loadStoredIndex(root);
            if (!loadedSuccessfully(loaded)) {
                return loadFailureStatus(state, loaded);
            }
        }
        return withOnDiskCoverage(toStatus(state), root);
    }

    public RetrievalStatus indexStatus() {
        if (asyncCoordinator == null) {
            return currentService().status();
        }
        // Feature 107 (FR-005): an operator's first call is typically index_status; auto-bind so a
        // CLI-indexed project reports its manifest on the very first call.
        ensureAutoBound();
        if (activeProjectRoot == null) {
            try {
                var candidate = autoBindRoot();
                if (candidate.isPresent()) {
                    var publication = GenerationPublication.inspect(candidate.get());
                    if (publication.incomplete()) {
                        return GenerationPublication.unavailable(candidate.get(), publication);
                    }
                }
            } catch (RuntimeException ex) {
                return notIndexedStatus();
            }
            return notIndexedStatus();
        }
        if (GenerationPublication.snapshotRecoveryPending(activeProjectRoot)) {
            return GenerationPublication.unavailable(activeProjectRoot, GenerationPublication.inspect(activeProjectRoot));
        }
        // In-progress (ACCEPTED/RUNNING) for the active root: report the in-progress async state with the
        // manifest's last-completed generation, reconciled per feature 104. Auto-bind only fires when
        // UNbound, so an in-progress job cannot race the coordinator here.
        AsyncIndexJobState inProgress = activeIndexingState();
        if (inProgress != null) {
            return inProgressStatus(inProgress, activeProjectRoot);
        }
        // Feature 107 (FR-005/FR-007): derive the ENTIRE payload from the active on-disk manifest, NOT the
        // in-memory async-job summary/diagnostics (which can be stale after an out-of-band reindex).
        var last = asyncCoordinator.status(activeProjectRoot);
        if (last.state() == AsyncIndexState.FAILED || last.state() == AsyncIndexState.STALE_LOCK) {
            return reconcileWithActiveGeneration(toStatus(last), activeProjectRoot);
        }
        return manifestDerivedStatus(activeProjectRoot);
    }

    /**
     * Feature 107 (FR-005/FR-006/FR-007): builds the {@code index_status} payload entirely from the active
     * on-disk {@link IndexingManifest} — generation, freshness, validationSummary, and diagnostics — so the
     * reported status matches what {@code search}/{@code cluster} read. Retains the feature-104
     * {@code index.generation_mismatch} WARN when the last-requested async generation differs from the
     * active on-disk generation (augments, never replaces, the manifest payload). An older manifest lacking
     * the persisted summary fields yields a status from the present fields plus a coded
     * {@code index.manifest_summary_unavailable}.
     */
    private RetrievalStatus manifestDerivedStatus(Path root) {
        // The async job's last-requested generation/jobId drive the 104 generation-mismatch WARN and are
        // carried through for observability (the manifest itself has no jobId).
        AsyncIndexJobState asyncState = asyncCoordinator.status(root);
        return statusReader.manifestDerived(root, asyncState.artifactGenerationId(), asyncState.jobId())
                .orElseGet(this::notIndexedStatus);
    }

    /**
     * Feature 107: an ACCEPTED/RUNNING async job for the active root reports the in-progress state with the
     * manifest's last-completed generation (via the 104 reconciliation) plus an
     * {@code index.indexing_in_progress} discipline diagnostic. It never fabricates a validation summary
     * from the partial run (the async RUNNING state carries a null summary).
     */
    private RetrievalStatus inProgressStatus(AsyncIndexJobState inProgress, Path root) {
        RetrievalStatus reconciled = reconcileWithActiveGeneration(toStatus(inProgress), root);
        List<Diagnostic> diagnostics = new java.util.ArrayList<>(reconciled.diagnostics());
        if (diagnostics.stream().noneMatch(d -> "index.indexing_in_progress".equals(d.code()))) {
            diagnostics.add(indexingInProgressDiagnostic());
        }
        return RetrievalStatus.async(reconciled.state(), reconciled.projectRoot(), reconciled.jobId(),
                reconciled.artifactGenerationId(), reconciled.graphGenerationId(), reconciled.freshness(),
                reconciled.requestedAt(), reconciled.startedAt(), reconciled.completedAt(),
                reconciled.queuePosition(),
                reconciled.timeInStateSeconds() == null ? 0L : reconciled.timeInStateSeconds(),
                diagnostics, reconciled.validationSummary());
    }

    private RetrievalStatus notIndexedStatus() {
        return statusReader.notIndexed("No active MCP project is bound.");
    }

    /**
     * Feature 107 US3 (FR-008/FR-009/FR-010): binds the active project to {@code projectRoot} (the shared
     * service method the MCP {@code switch_project} tool and CLI {@code switch-project} command both call)
     * and returns the manifest-derived status for the bound project. On a root with no READABLE on-disk
     * index the prior active binding is PRESERVED and a bounded {@code NOT_INDEXED} status carrying a coded
     * {@code index.switch_failed} diagnostic (naming the requested root) is returned.
     *
     * <p>Feature 345 (final-review C1): "readable" is {@link CoverageVerdictEvaluator#loadedSuccessfully},
     * NOT {@code "FRESH"}. Gating it on {@code FRESH} made every generation this feature demoted to
     * {@code INVALID} unbindable — and with nothing bound, {@code traverse}, {@code impact} and
     * {@code get_test_coverage} all answer "not indexed" about a project that is indexed.
     *
     * <p><b>Round 2 correction — this is NOT the only bind route.</b> The round-1 note here claimed it
     * was, and that false claim is precisely why {@link #ensureAutoBound()} kept its own {@code FRESH}-only
     * gate for a whole review round. There are exactly TWO bind routes: this explicit one (an
     * Advanced-tier tool) and {@code ensureAutoBound()} (first-read auto-bind, the DEFAULT-tier route and
     * therefore the production one). Both gate on the shared predicate; a third must too. Never throws; reads
     * only the named project's {@code .effective-retrieval} workspace (offline + least-privilege). Idempotent
     * re-switch to the already-active root returns the current manifest-derived status.
     */
    public RetrievalStatus switchProject(Path projectRoot) {
        return switchProject(projectRoot, false);
    }

    RetrievalStatus bindAgent(Path root) {
        return switchProject(root, true);
    }

    private RetrievalStatus switchProject(Path projectRoot, boolean readOnly) {
        Objects.requireNonNull(projectRoot, "projectRoot");
        Path root = projectRoot.toAbsolutePath().normalize();
        if (runtimeFactory == null) {
            // Embedded/test single-service mode: there is no per-root binding machinery to switch with.
            return switchFailedStatus(root);
        }
        synchronized (bindLock) {
            try {
                RetrievalService candidate = boundServices().computeIfAbsent(root, runtimeFactory::create);
                RetrievalStatus loaded = candidate.loadStoredIndex(root);
                if (!loadedSuccessfully(loaded)) {
                    // Preserve the prior active binding (a failed switch never unbinds a working project).
                    return switchFailedStatus(root);
                }
                activeService = candidate;
                activeProjectRoot = root;
            } catch (RuntimeException ex) {
                return switchFailedStatus(root);
            } finally {
                // The bind window closes here: the service is installed (or the switch failed), so
                // this thread is no longer mid-use and must stop protecting the root.
                boundServices().releaseHandedOut();
            }
        }
        if (readOnly) return statusReader.manifestDerived(root, null, null).orElseGet(() -> switchFailedStatus(root));
        return manifestDerivedStatus(root);
    }

    private RetrievalStatus switchFailedStatus(Path root) {
        return statusReader.switchFailed(root);
    }

    /**
     * Feature 316 (FR-011/FR-011a): connect-time index status for MCP {@code initialize}, read
     * WITHOUT binding the active project and WITHOUT opening the Lucene/graph snapshot.
     *
     * <p>This exists because the no-arg {@link #indexStatus()} cannot be used at connect. That
     * overload calls {@code ensureAutoBound()}, which on an unbound facade calls
     * {@code loadStoredIndex(root)} — a full snapshot load — and mutates {@code activeService} /
     * {@code activeProjectRoot}. A freshly launched MCP server is unbound by definition, so wiring
     * {@code indexStatus()} into {@code initialize} would pay a snapshot load on the common connect
     * and make binding a side effect of saying hello. ROADMAP #93 recommended exactly that; the
     * recommendation is superseded here.
     *
     * <p>Composed from the two halves that are already load-free: {@link #autoBindRoot()} (an
     * environment override, else the single resolvable on-disk project — a manifest-presence check)
     * and {@link #manifestDerivedStatus(Path)} (manifest + async job record). When the facade is
     * ALREADY bound this reports the bound root, so an in-session connect is not told "unbound"
     * merely because this method declines to bind.
     *
     * <p>Never throws: any failure reads as unavailable status, and {@code initialize} must succeed.
     */
    public RetrievalStatus connectTimeIndexStatus() {
        try {
            if (asyncCoordinator == null) {
                // Embedded single-service mode (the public McpRetrievalFacade(RetrievalService)
                // constructor). There is no manifest/coordinator machinery to compose here, and no
                // auto-bind either: currentService() returns the service the CALLER already
                // constructed — it never creates or binds one — so this arm cannot load a snapshot
                // that is not already open. The production path (withRuntimeFactory) always wires a
                // coordinator and therefore never reaches this branch; both facts are pinned by
                // ConnectTimeIndexStatusTest.
                return currentService().status();
            }
            Path root = activeProjectRoot;
            if (root == null) {
                root = autoBindRoot().orElse(null);
            }
            if (root == null) {
                return notIndexedStatus();
            }
            if (GenerationPublication.snapshotRecoveryPending(root)) {
                return GenerationPublication.unavailable(root, GenerationPublication.inspect(root));
            }
            // Read the coordinator ONCE and reuse it below. manifestDerivedStatus would query it a
            // second time, and that call is not free: AsyncIndexingCoordinator.status attempts the
            // writer lock and can persist a recovered record (feature 248), so a connect that asked
            // twice would take that path twice.
            AsyncIndexJobState state = asyncCoordinator.status(root);
            if (state != null
                    && (state.state() == AsyncIndexState.ACCEPTED
                            || state.state() == AsyncIndexState.RUNNING)) {
                return inProgressStatus(state, root);
            }
            RetrievalStatus manifestDerived = statusReader
                    .manifestDerived(root, state == null ? null : state.artifactGenerationId(),
                            state == null ? null : state.jobId())
                    .orElseGet(this::notIndexedStatus);
            return withResolvedRoot(manifestDerived, root);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /**
     * Feature 316: keep the RESOLVED root on a status that did not carry one.
     *
     * <p>{@code manifestDerivedStatus} falls back to {@link #notIndexedStatus()} when the root has
     * no manifest, and that fallback deliberately has a null {@code projectRoot} because its other
     * caller means "nothing is bound". At connect the two are different messages: a root that
     * resolved but is not indexed must be NAMED, so the agent is told which directory to index
     * instead of being handed the generic placeholder that the unbound class uses. Without this the
     * connect path reports "no project is bound" for a project sitting right there.
     */
    private static RetrievalStatus withResolvedRoot(RetrievalStatus status, Path root) {
        if (status == null || (status.projectRoot() != null && !status.projectRoot().isBlank())) {
            return status;
        }
        return RetrievalStatus.async(status.state(), root.toString(), status.jobId(),
                status.artifactGenerationId(), status.graphGenerationId(), status.freshness(),
                status.requestedAt(), status.startedAt(), status.completedAt(),
                status.queuePosition(),
                status.timeInStateSeconds() == null ? 0L : status.timeInStateSeconds(),
                status.diagnostics(), status.validationSummary());
    }

    public RetrievalStatus indexStatus(Path projectRoot) {
        if (asyncCoordinator == null) {
            return currentService().status();
        }
        Path root = projectRoot.toAbsolutePath().normalize();
        if (GenerationPublication.snapshotRecoveryPending(root)) {
            return GenerationPublication.unavailable(root, GenerationPublication.inspect(root));
        }
        AsyncIndexJobState state = asyncCoordinator.status(root);
        // Feature 120: a fresh MCP server over a CLI-indexed root has NO async job for that root, so the
        // coordinator returns NOT_INDEXED — but a FRESH on-disk manifest (what search/cluster actually read)
        // may exist. Route NOT_INDEXED through the SAME manifest-derived status the no-arg indexStatus() uses
        // so the manifest reports SUCCEEDED/FRESH instead of a false NOT_INDEXED (when no manifest exists the
        // shared reader still yields NOT_INDEXED, FR-003). Binding-free: manifestDerivedStatus only reads the
        // manifest and re-queries the coordinator; it never binds active*.
        // Feature 174 (FR-013): manifestDerived now ALSO compares the sidecar compatibility fingerprint, so
        // an incompatible on-disk index whose manifest exists returns INCOMPATIBLE here (NOT a false FRESH) —
        // closing the silent-stale fast-path hole on the MCP indexStatus(Path) auto-bind route.
        if (state.state() == AsyncIndexState.NOT_INDEXED) {
            return manifestDerivedStatus(root);
        }
        // Feature 248 (FR-006 / T014): a STALE_LOCK coordinator result gets the SAME manifest recovery the
        // NOT_INDEXED branch already gets. This is the DEFENSIVE mirror for the case where the facade's
        // coordinator was constructed WITHOUT the real ManifestFreshnessProbe (older/embedded wiring): the
        // coordinator would return STALE_LOCK rather than recovering it. With the production probe wired
        // (withRuntimeFactory, FR-013) the coordinator recovers STALE_LOCK to REUSED upstream, so this
        // branch is not reached in production — but it keeps the read correct either way. A held lock or no
        // FRESH manifest falls through to the existing STALE (toStatus) report (C9). The recovery is read-only
        // here (it does NOT persist — the sticky persist is the coordinator's job; INV-4).
        if (state.state() == AsyncIndexState.STALE_LOCK) {
            RetrievalStatus recovered = staleLockManifestRecovery(state, root);
            if (recovered != null) {
                return recovered;
            }
        }
        if (state.state() == AsyncIndexState.SUCCEEDED || state.state() == AsyncIndexState.REUSED) {
            // Use the cached service (via boundServices) so the idempotency guard in loadStoredIndex
            // skips repeated Lucene loads when the generation has already been loaded.
            // NOTE: We do NOT call bindActiveService(root) here because index_status(Path) must remain
            // side-effect-free with respect to active-project binding — only index_project should bind.
            RetrievalService cachedService = boundServices().computeIfAbsent(root, runtimeFactory::create);
            RetrievalStatus loaded = cachedService.loadStoredIndex(root);
            if (!loadedSuccessfully(loaded)) {
                return loadFailureStatus(state, loaded);
            }
        }
        return withOnDiskCoverage(reconcileWithActiveGeneration(toStatus(state), root), root);
    }

    public List<RankedResult> searchArtifacts(
            String query,
            String kindFilter,
            String moduleFilter,
            RetrievalControls controls
    ) {
        ensureAutoBound();
        return currentService().searchArtifacts(query, kindFilter, moduleFilter, controls);
    }

    /** Standalone live status. To render a search, use the status captured in {@link ServedSearch}. */
    public RetrievalStatus servedStatus() {
        ensureAutoBound();
        return currentService().status();
    }

    /** A response and the identity used to render and cache it, captured together for this call. */
    public record ServedSearch<T>(T result, RetrievalStatus status, String binding) {}

    private record SearchBinding(RetrievalService service, Path root, String key) {}

    private static RetrievalStatus searchStatus(RetrievalService selected) {
        RetrievalStatus status = selected.status();
        // A transient verification failure can disappear before readVerified's final inspection.
        // An unavailable status cannot tell us whether the rows need a degradation warning.
        if (status.artifactGenerationId() == null) {
            for (Diagnostic diagnostic : status.diagnostics()) {
                if ("index.publication_incomplete".equals(diagnostic.code())) {
                    throw new IndexAttemptFailure(diagnostic);
                }
            }
        }
        return status;
    }

    private SearchBinding searchBinding() {
        ensureAutoBound();
        synchronized (bindLock) {
            Path root = activeProjectRoot;
            // Protect even a formerly active service from eviction until gateway dispatch returns.
            RetrievalService selected = root == null ? currentService()
                    : boundServices().computeIfAbsent(root, runtimeFactory::create);
            return new SearchBinding(selected, root, bindingKey());
        }
    }

    public AgentNavigationResponse<RankedResult> searchArtifactsForAgent(
            String query,
            String kindFilter,
            String moduleFilter,
            RetrievalControls controls
    ) {
        ensureAutoBound();
        return currentService().searchArtifactsForAgent(query, kindFilter, moduleFilter, controls);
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

    /** Feature 091a (C3): carries the boundary-detected invalid-testScope flag to the shared service. */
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
     * Feature 289: carries the boundary-detected invalid-minConfidence/invalid-phase flags (in addition
     * to invalidTestScope) to the shared service, mirroring the same fall-back-not-fail precedent.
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
        return searchPage(query, kindFilter, moduleFilter, controls, cursor, invalidTestScope,
                invalidMinConfidence, invalidPhase).result();
    }

    public ServedSearch<AgentNavigationResponse<RankedResult>> searchPage(
            String query, String kindFilter, String moduleFilter, RetrievalControls controls, String cursor,
            boolean invalidTestScope, boolean invalidMinConfidence, boolean invalidPhase) {
        SearchBinding binding = searchBinding();
        RetrievalService selected = binding.service();
        boolean indexing = activeIndexingState(binding.root()) != null;
        if (indexing) {
            RetrievalStatus prior = selected.status();
            if (prior.artifactGenerationId() == null) {
                return new ServedSearch<>(indexingInProgressResponse(), prior, binding.key());
            }
        }
        // Same-root nested reads join this window. Verification closes only after health is captured.
        return selected.readVerified(() -> {
            var response = selected.searchArtifactsForAgent(query, kindFilter, moduleFilter, controls,
                    cursor, invalidTestScope, invalidMinConfidence, invalidPhase);
            return new ServedSearch<>(indexing ? withIndexingDiagnostic(response) : withBindingVerdict(response),
                    searchStatus(selected), binding.key());
        });
    }

    /**
     * Feature 317: apply feature 175's binding-verdict rewrite to {@code search_artifacts}, exactly as
     * {@link #traverse} and {@code tracePath} already do.
     *
     * <p>Before 317 this surface never emitted {@code retrieval.not_indexed}, so there was nothing to
     * rewrite. Now that it does, omitting the rewrite would make two tools describe one facade state
     * with two different codes — {@code traverse} saying {@code index.incompatible_index} while
     * {@code search_artifacts} said {@code retrieval.not_indexed} for the same unbound facade. That
     * divergence was found by the final review, and it is precisely the vocabulary split FR-003
     * exists to prevent, so it is closed here rather than documented as a known difference.
     */
    private AgentNavigationResponse<RankedResult> withBindingVerdict(
            AgentNavigationResponse<RankedResult> response) {
        UnboundDiagnosis diagnosis = unboundDiagnosisFor("NOT_INDEXED", response.diagnostics());
        if (diagnosis == null || !response.diagnostics().contains("retrieval.not_indexed")) {
            return response;
        }
        // Feature 351 (FR-016/RC-003): carry the served tokenization mode across this REBUILD. The
        // back-compat constructors default it to null, so without this the MCP surface returned
        // "tokenizationMode": null on this branch while the CLI -- which passes the response through
        // untouched -- printed the real value for the same project in the same state. That is exactly
        // the one-surface-only asymmetry FR-016 exists to prevent.
        return rebuiltWith(response, replaceNotIndexedCode(response.diagnostics(), diagnosis.code()),
                response.pageInfo());
    }

    /**
     * Feature 516 (plan D5, spec amendment A1): the one rebuild both search rewrites use. It keeps every component
     * but the diagnostics and {@code pageInfo}, including {@code queryGrounding}: the constructors these rebuilds
     * used before dropped it, so a grounding-arm page lost 507's {@code noExactMatch} on MCP while the CLI, which
     * passes the response through, kept it. {@code queryReduction} and {@code queryBounds} are still not carried
     * (pre-existing, recorded as a residual).
     */
    static AgentNavigationResponse<RankedResult> rebuiltWith(AgentNavigationResponse<RankedResult> response,
            List<String> diagnostics, PageInfo pageInfo) {
        return new AgentNavigationResponse<>(response.generationId(), response.data(), response.summary(),
                response.followupHandles(), response.truncated(), response.responseSizeBytes(),
                response.continuation(), diagnostics, response.responseConfidence(), response.refinementHints(),
                pageInfo, response.tokenizationMode(), response.queryGrounding());
    }

    public RetrievalEnvelope<Artifact> getArtifact(String artifactId) {
        ensureAutoBound();
        AsyncIndexJobState indexing = activeIndexingState();
        RetrievalService current = currentService();
        RetrievalEnvelope<Artifact> envelope = current.readVerified(() -> {
            RetrievalStatus status = current.status();
            List<Diagnostic> diagnostics = indexing == null ? List.of() : List.of(indexingInProgressDiagnostic());
            return GetArtifactEnvelopes.build(artifactId, current.getArtifact(artifactId), status,
                    indexing != null, diagnostics);
        });
        // Feature 175 (FR-003/FR-006/I2): when the project is unbound after auto-bind and the artifact lookup
        // failed for the not-indexed reason, replace the generic envelope error with the honest binding
        // verdict (genuine / ambiguous / structured-174-INCOMPATIBLE). getArtifact derives its own status, so
        // this keeps its INCOMPATIBLE diagnostic equal to the other carriers' (T019b).
        if (activeProjectRoot == null && isNotIndexedError(envelope)) {
            UnboundDiagnosis diagnosis = diagnoseUnbound();
            if (!diagnosis.none()) {
                return reError(envelope, diagnosis);
            }
        }
        return envelope;
    }

    private static boolean isNotIndexedError(RetrievalEnvelope<Artifact> envelope) {
        return envelope.error() != null && "generation.not_indexed".equals(envelope.error().code());
    }

    /** Feature 175: rebuild the get_artifact envelope's error to carry the binding diagnosis (code + message). */
    private RetrievalEnvelope<Artifact> reError(RetrievalEnvelope<Artifact> envelope, UnboundDiagnosis diagnosis) {
        Diagnostic d = diagnosis.diagnostic();
        List<Diagnostic> diagnostics = new java.util.ArrayList<>(envelope.diagnostics());
        diagnostics.add(d);
        io.effective.retrieval.core.api.contract.RetrievalError error =
                new io.effective.retrieval.core.api.contract.RetrievalError(d.code(), d.message(),
                        d.recommendedAction(), false, d.details());
        return new RetrievalEnvelope<>(envelope.generation(), diagnostics, envelope.truncated(),
                envelope.truncation(), null, error);
    }

    public ArtifactStructure describeArtifactStructure(StructureRequest request) {
        ensureAutoBound();
        return currentService().describeStructure(request);
    }

    public ClusterPacket clusterForArtifact(ClusterForArtifactRequest request) {
        ensureAutoBound();
        return currentService().clusterForArtifact(request);
    }

    public ClusterPacket describeCluster(DescribeClusterRequest request) {
        ensureAutoBound();
        return routeClusterPacket(currentService().describeCluster(request));
    }

    public ClusterPacket listClusters(ListClustersRequest request) {
        ensureAutoBound();
        return routeClusterPacket(currentService().listClusters(request));
    }

    /**
     * Feature 175 (D2): shared cluster adapter. When the project is unbound after auto-bind and the packet is
     * the unbound/not-indexed packet (generation {@code "not-indexed"}), inject the binding diagnosis into the
     * packet's diagnostics. A clustering-disabled-but-bound packet (FRESH generation) is left untouched.
     */
    private ClusterPacket routeClusterPacket(ClusterPacket packet) {
        if (activeProjectRoot != null || !"not-indexed".equals(packet.generation())) {
            return packet;
        }
        UnboundDiagnosis diagnosis = diagnoseUnbound();
        if (diagnosis.none()) {
            return packet;
        }
        List<Diagnostic> diagnostics = new java.util.ArrayList<>(packet.diagnostics());
        diagnostics.add(diagnosis.diagnostic());
        return new ClusterPacket(packet.generation(), packet.cluster(), packet.summary(), packet.members(),
                packet.lineage(), packet.clusters(), packet.totalClusterCount(), packet.nextCursor(),
                packet.evidence(), diagnostics, packet.truncation(), packet.followupHandles(),
                packet.responseConfidence());
    }

    /**
     * Feature 111: the bounded {@code get_architecture} overview for the active binding. Best-effort
     * auto-bind first (mirrors the other read tools), then delegates to the active service's shared
     * architecture-overview service. Unbound/unindexed → {@code architecture.not_indexed} (never throws).
     */
    public io.effective.retrieval.core.runtime.architecture.ArchitectureOverview getArchitecture() {
        ensureAutoBound();
        return currentService().getArchitecture();
    }

    /**
     * Feature 111: the overview for an EXPLICIT project root (the optional {@code get_architecture}
     * {@code projectRoot} input). Resolves/loads that root's service (without mutating the active binding)
     * and delegates. A missing/unreadable index returns the not-indexed envelope.
     */
    public io.effective.retrieval.core.runtime.architecture.ArchitectureOverview getArchitecture(Path projectRoot) {
        if (projectRoot == null) {
            return getArchitecture();
        }
        if (runtimeFactory == null) {
            return currentService().getArchitecture();
        }
        Path root = projectRoot.toAbsolutePath().normalize();
        RetrievalService cachedService = boundServices().computeIfAbsent(root, runtimeFactory::create);
        cachedService.loadStoredIndex(root);
        return cachedService.getArchitecture();
    }

    /**
     * Feature 113: the bounded {@code get_test_coverage} view for the active binding. Best-effort auto-bind
     * first (mirrors the other read tools), then delegates to the active service's shared coverage service.
     * Unbound/unindexed/unknown subject → {@code test_coverage.not_indexed} (never throws).
     */
    public io.effective.retrieval.core.runtime.coverage.TestCoverageView getTestCoverage(String subjectId) {
        ensureAutoBound();
        return currentService().getTestCoverage(subjectId);
    }

    /**
     * Feature 113: the coverage view for an EXPLICIT project root (the optional {@code get_test_coverage}
     * {@code projectRoot} input). Resolves/loads that root's service (without mutating the active binding)
     * and delegates. A missing/unreadable index returns the not-indexed envelope.
     */
    public io.effective.retrieval.core.runtime.coverage.TestCoverageView getTestCoverage(
            String subjectId, Path projectRoot) {
        if (projectRoot == null) {
            return getTestCoverage(subjectId);
        }
        if (runtimeFactory == null) {
            return currentService().getTestCoverage(subjectId);
        }
        Path root = projectRoot.toAbsolutePath().normalize();
        RetrievalService cachedService = boundServices().computeIfAbsent(root, runtimeFactory::create);
        cachedService.loadStoredIndex(root);
        return cachedService.getTestCoverage(subjectId);
    }

    /**
     * Feature 086: the bounded {@code assemble_fix_context} packet for the active binding. Best-effort
     * auto-bind first (mirrors the other read tools), then delegates to the active service's shared fix-context
     * service. Unbound/unindexed/unknown subject → {@code fix_context.not_indexed}; non-java.method →
     * {@code fix_context.unsupported_subject_kind} (never throws).
     */
    public io.effective.retrieval.core.runtime.fixcontext.FixContextPacket assembleFixContext(String subjectId) {
        ensureAutoBound();
        return currentService().assembleFixContext(subjectId);
    }

    /** Feature 180: the deterministic {@code assemble_related_context} packet (shared service path). */
    public io.effective.retrieval.core.runtime.context.RelatedContextResponse assembleRelatedContext(
            io.effective.retrieval.core.runtime.context.RelatedContextRequest request) {
        ensureAutoBound();
        return currentService().assembleRelatedContext(request);
    }

    /** Feature 180: the related-context packet for an EXPLICIT project root (without mutating the binding). */
    public io.effective.retrieval.core.runtime.context.RelatedContextResponse assembleRelatedContext(
            io.effective.retrieval.core.runtime.context.RelatedContextRequest request, Path projectRoot) {
        if (projectRoot == null) {
            return assembleRelatedContext(request);
        }
        if (runtimeFactory == null) {
            return currentService().assembleRelatedContext(request);
        }
        Path root = projectRoot.toAbsolutePath().normalize();
        RetrievalService cachedService = boundServices().computeIfAbsent(root, runtimeFactory::create);
        cachedService.loadStoredIndex(root);
        return cachedService.assembleRelatedContext(request);
    }

    /**
     * Feature 086: the fix-context packet for an EXPLICIT project root (the optional {@code projectRoot}
     * input). Resolves/loads that root's service (without mutating the active binding) and delegates. A
     * missing/unreadable index returns the not-indexed envelope.
     */
    public io.effective.retrieval.core.runtime.fixcontext.FixContextPacket assembleFixContext(
            String subjectId, Path projectRoot) {
        if (projectRoot == null) {
            return assembleFixContext(subjectId);
        }
        if (runtimeFactory == null) {
            return currentService().assembleFixContext(subjectId);
        }
        Path root = projectRoot.toAbsolutePath().normalize();
        RetrievalService cachedService = boundServices().computeIfAbsent(root, runtimeFactory::create);
        cachedService.loadStoredIndex(root);
        return cachedService.assembleFixContext(subjectId);
    }

    /**
     * Feature 212 (RC1a): the bounded {@code assemble_review_context} packet for the active binding.
     * Best-effort auto-bind first (mirrors the other read tools), then delegates to the active service's
     * shared review-context service. Unbound/unindexed → honest {@code NOT_INDEXED} envelope (never throws).
     */
    public io.effective.retrieval.core.api.model.review.ReviewPacket assembleReviewContext(
            String role,
            List<io.effective.retrieval.core.api.model.review.ReviewTarget> targets,
            List<io.effective.retrieval.core.api.model.review.ReviewFragment> fragments,
            io.effective.retrieval.core.api.model.review.ReviewControls controls,
            io.effective.retrieval.core.api.model.review.ReviewExecution execution,
            String cursor) {
        ensureAutoBound();
        return currentService().assembleReviewContext(role, targets, fragments, controls, execution, cursor);
    }

    /** Feature 212 (RC1a): the review-context packet for an EXPLICIT project root (without mutating binding). */
    public io.effective.retrieval.core.api.model.review.ReviewPacket assembleReviewContext(
            String role,
            List<io.effective.retrieval.core.api.model.review.ReviewTarget> targets,
            List<io.effective.retrieval.core.api.model.review.ReviewFragment> fragments,
            io.effective.retrieval.core.api.model.review.ReviewControls controls,
            io.effective.retrieval.core.api.model.review.ReviewExecution execution,
            String cursor, Path projectRoot) {
        if (projectRoot == null) {
            return assembleReviewContext(role, targets, fragments, controls, execution, cursor);
        }
        if (runtimeFactory == null) {
            return currentService().assembleReviewContext(role, targets, fragments, controls, execution,
                    cursor);
        }
        Path root = projectRoot.toAbsolutePath().normalize();
        RetrievalService cachedService = boundServices().computeIfAbsent(root, runtimeFactory::create);
        cachedService.loadStoredIndex(root);
        return cachedService.assembleReviewContext(role, targets, fragments, controls, execution, cursor);
    }

    /** Feature 215 (RC2b): unified review-context entry with structured architecture {@code claims}. */
    public io.effective.retrieval.core.api.model.review.ReviewPacket assembleReviewContext(
            String role,
            List<io.effective.retrieval.core.api.model.review.ReviewTarget> targets,
            List<io.effective.retrieval.core.api.model.review.ReviewFragment> fragments,
            io.effective.retrieval.core.api.model.review.ReviewControls controls,
            io.effective.retrieval.core.api.model.review.ReviewExecution execution,
            String cursor, Path projectRoot,
            List<io.effective.retrieval.core.api.model.review.ClaimInput> claims) {
        if (projectRoot == null) {
            ensureAutoBound();
            return currentService().assembleReviewContext(role, targets, fragments, controls, execution, cursor,
                    claims);
        }
        if (runtimeFactory == null) {
            return currentService().assembleReviewContext(role, targets, fragments, controls, execution, cursor,
                    claims);
        }
        Path root = projectRoot.toAbsolutePath().normalize();
        RetrievalService cachedService = boundServices().computeIfAbsent(root, runtimeFactory::create);
        cachedService.loadStoredIndex(root);
        return cachedService.assembleReviewContext(role, targets, fragments, controls, execution, cursor, claims);
    }

    /**
     * Feature 168: the EVOLVED packet for the active binding with an optional {@code tokenBudget} (BYTES
     * guarantee) + {@code intent} (Tier-2+ re-weighting). Best-effort auto-bind first, then delegates to the
     * active service's shared fix-context service. {@code tokenBudget} null ⇒ NO token budget applied.
     */
    public io.effective.retrieval.core.runtime.fixcontext.FixContextPacket assembleFixContext(
            String subjectId, Integer tokenBudget,
            io.effective.retrieval.core.runtime.fixcontext.Intent intent) {
        ensureAutoBound();
        return currentService().assembleFixContext(subjectId, tokenBudget, intent);
    }

    /** Feature 168: the EVOLVED packet for an EXPLICIT project root (budget/intent). */
    public io.effective.retrieval.core.runtime.fixcontext.FixContextPacket assembleFixContext(
            String subjectId, Integer tokenBudget,
            io.effective.retrieval.core.runtime.fixcontext.Intent intent, Path projectRoot) {
        if (projectRoot == null) {
            return assembleFixContext(subjectId, tokenBudget, intent);
        }
        if (runtimeFactory == null) {
            return currentService().assembleFixContext(subjectId, tokenBudget, intent);
        }
        Path root = projectRoot.toAbsolutePath().normalize();
        RetrievalService cachedService = boundServices().computeIfAbsent(root, runtimeFactory::create);
        cachedService.loadStoredIndex(root);
        return cachedService.assembleFixContext(subjectId, tokenBudget, intent);
    }

    /**
     * Feature 151: the bounded {@code validate_refactoring} result for the active binding. Best-effort
     * auto-bind first (mirrors the other read tools), then delegates to the active service's shared
     * validate-refactoring service. Error paths return the pinned envelopes and are NEVER SAFE (never throws).
     */
    public io.effective.retrieval.core.runtime.validate.ValidationResult validateRefactoring(
            String subjectId, String changeType, String newName, String newSignature, String newPath,
            boolean includeInferred) {
        ensureAutoBound();
        return currentService().validateRefactoring(subjectId, changeType, newName, newSignature, newPath,
                includeInferred);
    }

    /**
     * Feature 151: the validate_refactoring result for an EXPLICIT project root (the optional
     * {@code projectRoot} input). Resolves/loads that root's service (without mutating the active binding) and
     * delegates. A missing/unreadable index returns the not-indexed envelope.
     */
    public io.effective.retrieval.core.runtime.validate.ValidationResult validateRefactoring(
            String subjectId, String changeType, String newName, String newSignature, String newPath,
            boolean includeInferred, Path projectRoot) {
        if (projectRoot == null) {
            return validateRefactoring(subjectId, changeType, newName, newSignature, newPath, includeInferred);
        }
        if (runtimeFactory == null) {
            return currentService().validateRefactoring(subjectId, changeType, newName, newSignature, newPath,
                    includeInferred);
        }
        Path root = projectRoot.toAbsolutePath().normalize();
        RetrievalService cachedService = boundServices().computeIfAbsent(root, runtimeFactory::create);
        cachedService.loadStoredIndex(root);
        return cachedService.validateRefactoring(subjectId, changeType, newName, newSignature, newPath,
                includeInferred);
    }

    /**
     * Feature 152: the bounded {@code recommend_tests} result for the active binding. Best-effort auto-bind
     * first (mirrors the other read tools), then delegates to the active service's shared recommend-tests
     * service. Error paths return the pinned envelopes (never throws).
     */
    public io.effective.retrieval.core.runtime.recommendtests.RecommendTestsResult recommendTests(
            java.util.List<String> artifactIds, boolean includeExtended, int maxTestsPerTier) {
        ensureAutoBound();
        return currentService().recommendTests(artifactIds, includeExtended, maxTestsPerTier);
    }

    /**
     * Feature 152: the recommend_tests result for an EXPLICIT project root (the optional {@code projectRoot}
     * input). Resolves/loads that root's service (without mutating the active binding) and delegates.
     */
    public io.effective.retrieval.core.runtime.recommendtests.RecommendTestsResult recommendTests(
            java.util.List<String> artifactIds, boolean includeExtended, int maxTestsPerTier, Path projectRoot) {
        if (projectRoot == null) {
            return recommendTests(artifactIds, includeExtended, maxTestsPerTier);
        }
        if (runtimeFactory == null) {
            return currentService().recommendTests(artifactIds, includeExtended, maxTestsPerTier);
        }
        Path root = projectRoot.toAbsolutePath().normalize();
        RetrievalService cachedService = boundServices().computeIfAbsent(root, runtimeFactory::create);
        cachedService.loadStoredIndex(root);
        return cachedService.recommendTests(artifactIds, includeExtended, maxTestsPerTier);
    }

    /**
     * Feature 191: the bounded {@code find_unreferenced} negative-search page for the active binding.
     * Best-effort auto-bind first (mirrors the other read tools), then delegates to the active
     * service's shared find-unreferenced service. 175 conventions: when the project is unbound after
     * auto-bind and the result is the not-indexed envelope, the generic
     * {@code find_unreferenced.not_indexed} diagnostic is REPLACED by the honest binding verdict
     * (genuine not-indexed / ambiguous / structured 174 INCOMPATIBLE). Never throws.
     */
    public io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedResult findUnreferenced(
            io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedRequest request) {
        ensureAutoBound();
        io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedResult result =
                currentService().findUnreferenced(request);
        if (activeProjectRoot != null
                || !io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedResult
                        .STATUS_NOT_INDEXED.equals(result.status())) {
            return result;
        }
        UnboundDiagnosis diagnosis = diagnoseUnbound();
        if (diagnosis.none()) {
            return result;
        }
        return result.withDiagnostics(replaceNotIndexedDiagnostic(result.diagnostics(),
                io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedReadModel.NOT_INDEXED,
                diagnosis.diagnostic()));
    }

    /**
     * Feature 236: the bounded {@code detect_smells} result for the active binding. Best-effort auto-bind
     * first (mirrors the other read tools), then delegates to the active service's shared
     * {@code GraphSmellService} path. Read-only; {@code snapshot==null} → {@code detect_smells.not_indexed};
     * loaded-but-empty → honest empty success. Never throws.
     */
    /**
     * Feature 321: the {@code check_facts} batch for the active binding. Best-effort auto-bind first
     * (mirrors the other read tools), then the SHARED {@code RetrievalService.checkFacts} path the
     * CLI also uses (Principle V). Propagates {@code NotIndexedException} so the tool can emit the
     * not-indexed ERROR envelope rather than a batch of negative verdicts.
     */
    public io.effective.retrieval.core.api.model.claims.ClaimBatchResult checkFacts(
            java.util.List<io.effective.retrieval.core.api.model.claims.FactClaim> claims) {
        ensureAutoBound();
        return currentService().checkFacts(claims);
    }

    public io.effective.retrieval.core.api.model.smell.DetectSmellsResult detectSmells(
            io.effective.retrieval.core.runtime.smells.DetectSmellsRequest request) {
        ensureAutoBound();
        return currentService().detectSmells(request);
    }

    /**
     * Feature 193: the bounded {@code explain_stack_trace} result for the active binding.
     * Best-effort auto-bind first (mirrors the other read tools), then delegates to the active
     * service's shared stack-trace explain service. 175 conventions: when the project is unbound
     * after auto-bind and the result is the not-indexed envelope, the generic
     * {@code explain_stack_trace.not_indexed} diagnostic is REPLACED by the honest binding verdict
     * (genuine not-indexed / ambiguous / structured 174 INCOMPATIBLE). Never throws.
     */
    public io.effective.retrieval.core.runtime.stacktrace.StackTraceExplainResult explainStackTrace(
            String stackTrace) {
        ensureAutoBound();
        io.effective.retrieval.core.runtime.stacktrace.StackTraceExplainResult result =
                currentService().explainStackTrace(stackTrace);
        if (activeProjectRoot != null
                || !io.effective.retrieval.core.runtime.stacktrace.StackTraceExplainResult
                        .STATUS_NOT_INDEXED.equals(result.status())) {
            return result;
        }
        UnboundDiagnosis diagnosis = diagnoseUnbound();
        if (diagnosis.none()) {
            return result;
        }
        return result.withDiagnostics(replaceNotIndexedDiagnostic(result.diagnostics(),
                io.effective.retrieval.core.runtime.stacktrace.StackTraceExplainResult.STATUS_NOT_INDEXED,
                diagnosis.diagnostic()));
    }

    /**
     * Feature 149: the bounded {@code get_code_fragment} entry point for the MCP surface. Best-effort
     * auto-bind first (mirrors the other read tools), then delegates to the active service's shared
     * {@link RetrievalService#getCodeFragment}. READ-ONLY: no indexing. Never throws; on error the
     * returned {@link io.effective.retrieval.core.runtime.source.FragmentResult} has
     * {@code content==null} and a single ERROR diagnostic.
     *
     * @param artifactId    the artifact ID to fetch a fragment for
     * @param evidenceIndex 0-based evidence index (null = primary = 0)
     * @param contextLines  extra context lines around the range (clamped: negative→0, >10→10)
     * @param projectRoot   explicit project root (null = use the active bound root)
     */
    public io.effective.retrieval.core.runtime.source.FragmentResult getCodeFragment(
            String artifactId,
            Integer evidenceIndex,
            int contextLines,
            Path projectRoot
    ) {
        ensureAutoBound();
        RetrievalService current = currentService();
        // Resolve the effective project root: explicit > active binding > fallback to CWD-derived root
        Path effectiveRoot = projectRoot != null
                ? projectRoot.toAbsolutePath().normalize()
                : (activeProjectRoot != null ? activeProjectRoot
                        : java.nio.file.Paths.get(System.getProperty("user.dir")).toAbsolutePath().normalize());
        return current.getCodeFragment(effectiveRoot, artifactId, evidenceIndex, contextLines,
                io.effective.retrieval.mcp.tools.GetCodeFragmentTool.MAX_RESPONSE_SIZE);
    }

    /**
     * Feature 094 T035 (D-4): exports the current project's workspace into a bundle at the given path.
     * Delegates entirely to the shared {@link RetrievalService} — same path as the CLI {@code snapshot export}
     * command (constitution V — no logic in the facade). Returns a bounded {@link RetrievalStatus}
     * (never throws).
     */
    public RetrievalStatus exportSnapshot(Path bundleTarget) {
        Objects.requireNonNull(bundleTarget, "bundleTarget");
        return currentService().exportSnapshot(bundleTarget);
    }

    /**
     * Feature 094 T035 (D-4): imports a bundle from the given path into the current project's workspace.
     * Delegates entirely to the shared {@link RetrievalService} — same path as the CLI {@code snapshot import}
     * command (constitution V — no logic in the facade). Returns a bounded {@link RetrievalStatus}
     * (never throws).
     */
    public RetrievalStatus importSnapshot(Path bundleSource, boolean overwrite) {
        Objects.requireNonNull(bundleSource, "bundleSource");
        return currentService().importSnapshot(bundleSource, overwrite);
    }

    public RetrievalService.TraverseResult traverse(RetrievalService.TraverseQuery query) {
        ensureAutoBound();
        RetrievalService.TraverseResult result = currentService().traverse(query);
        // Feature 175 (FR-006/O1): code-only carrier — replace the generic retrieval.not_indexed CODE with the
        // binding-verdict CODE (index.incompatible_index / mcp.multiple_indexed_projects / index.not_indexed).
        UnboundDiagnosis diagnosis = unboundDiagnosisFor(result.freshness(), result.diagnostics());
        if (diagnosis != null) {
            // Feature 254: diagnostics-only rewrite — MUST copy whyNot() through, else it is silently
            // dropped by the 5-arg TraverseResult reconstruction.
            result = new RetrievalService.TraverseResult(result.freshness(), result.paths(), result.truncated(),
                    replaceNotIndexedCode(result.diagnostics(), diagnosis.code()), result.whyNot());
        }
        // Feature 176: traverse absorbs trace_path — preserve the during-indexing augmentation trace_path
        // emitted (index.indexing_in_progress when an indexing job is active) so the absorbed path-query
        // surface keeps the same diagnostic fidelity.
        if (activeIndexingState() == null) {
            return result;
        }
        List<String> diagnostics = new java.util.ArrayList<>(result.diagnostics());
        if (!diagnostics.contains("index.indexing_in_progress")) {
            diagnostics.add("index.indexing_in_progress");
        }
        // Feature 254: the second diagnostics-only rewrite — MUST copy whyNot() through too.
        return new RetrievalService.TraverseResult(result.freshness(), result.paths(), result.truncated(),
                diagnostics, result.whyNot());
    }

    public RetrievalService.TracePathResult tracePath(String fromArtifactId, String toArtifactId) {
        ensureAutoBound();
        RetrievalService.TracePathResult result = currentService().tracePath(fromArtifactId, toArtifactId);
        UnboundDiagnosis pathDiagnosis = unboundDiagnosisFor(result.freshness(), result.diagnostics());
        if (pathDiagnosis != null) {
            result = new RetrievalService.TracePathResult(result.freshness(), result.paths(), result.hops(),
                    replaceNotIndexedCode(result.diagnostics(), pathDiagnosis.code()));
        }
        if (activeIndexingState() == null) {
            return result;
        }
        List<String> diagnostics = new java.util.ArrayList<>(result.diagnostics());
        if (!diagnostics.contains("index.indexing_in_progress")) {
            diagnostics.add("index.indexing_in_progress");
        }
        return new RetrievalService.TracePathResult(result.freshness(), result.paths(), result.hops(), diagnostics);
    }

    public ImpactResult impact(ImpactQuery query) {
        ensureAutoBound();
        return decorateImpact(currentService().impact(query));
    }

    public record ServedCoverage(io.effective.retrieval.core.runtime.coverage.CoveragePageRead read, String binding) {}

    public ServedCoverage coveragePage(String id, Path projectRoot,
                                       io.effective.retrieval.core.runtime.coverage.CoveragePageRequest request) {
        if (projectRoot == null) {
            var selected = searchBinding();
            return new ServedCoverage(selected.service().getTestCoveragePage(id, request), selected.key());
        }
        Path root = projectRoot.toAbsolutePath().normalize();
        RetrievalService service = runtimeFactory == null ? currentService()
                : boundServices().computeIfAbsent(root, runtimeFactory::create);
        if (runtimeFactory != null) service.loadStoredIndex(root);
        return new ServedCoverage(service.getTestCoveragePage(id, request.atRoot(root)), null);
    }

    record ServedImpact(ImpactResult result, String binding) {}

    ServedImpact servedImpact(ImpactQuery query) {
        var selected = searchBinding();
        return new ServedImpact(decorateImpact(selected.service().impact(query)), selected.key());
    }

    private ImpactResult decorateImpact(ImpactResult result) {
        // Feature 175 (FR-003/FR-006): inject the binding verdict in place of the generic impact.not_indexed.
        UnboundDiagnosis diagnosis = unboundDiagnosisForDiagnostics(result.freshnessState(),
                result.diagnostics(), "impact.not_indexed");
        if (diagnosis != null) {
            // Feature 512: a copier, so the rewrite keeps every component (originLocation, histogram included).
            result = result.withDiagnostics(
                    replaceNotIndexedDiagnostic(result.diagnostics(), "impact.not_indexed", diagnosis.diagnostic()));
        }
        if (activeIndexingState() == null) {
            return result;
        }
        List<Diagnostic> diagnostics = new java.util.ArrayList<>(result.diagnostics());
        diagnostics.add(indexingInProgressDiagnostic());
        // Feature 512: before this, the rebuild here dropped pageInfo, uncertainty and the kind histogram while
        // indexing was active. The copier keeps every component, originLocation included.
        return result.withDiagnostics(diagnostics);
    }

    /**
     * Feature 204 — the bounded {@code query_graph} path. Auto-binds, delegates to
     * {@code currentService().queryGraph(...)}, then applies the Diagnostic-typed not-indexed rewrite
     * (I1: {@code unboundDiagnosisForDiagnostics} + {@code replaceNotIndexedDiagnostic}, mirroring
     * {@code impact}/{@code explainFlow} — NOT the traverse string-code variant, since GraphQueryResult
     * carries {@code List<Diagnostic>}) and the indexing-in-progress augmentation.
     */
    public RetrievalService.GraphQueryResult queryGraph(RetrievalService.GraphQueryRequest request) {
        ensureAutoBound();
        RetrievalService.GraphQueryResult result = currentService().queryGraph(request);
        io.effective.retrieval.core.api.model.GenerationFreshnessState freshnessState =
                "NOT_INDEXED".equals(result.freshness())
                        ? io.effective.retrieval.core.api.model.GenerationFreshnessState.NOT_INDEXED
                        : io.effective.retrieval.core.api.model.GenerationFreshnessState.CURRENT;
        UnboundDiagnosis diagnosis = unboundDiagnosisForDiagnostics(freshnessState,
                result.diagnostics(), io.effective.retrieval.core.api.model.GraphQueryDiagnosticCodes.NOT_INDEXED);
        if (diagnosis != null) {
            result = new RetrievalService.GraphQueryResult(result.freshness(), result.nodes(), result.buckets(),
                    result.expansionCount(), result.truncated(),
                    replaceNotIndexedDiagnostic(result.diagnostics(),
                            io.effective.retrieval.core.api.model.GraphQueryDiagnosticCodes.NOT_INDEXED,
                            diagnosis.diagnostic()));
        }
        if (activeIndexingState() == null) {
            return result;
        }
        List<Diagnostic> diagnostics = new java.util.ArrayList<>(result.diagnostics());
        diagnostics.add(indexingInProgressDiagnostic());
        return new RetrievalService.GraphQueryResult(result.freshness(), result.nodes(), result.buckets(),
                result.expansionCount(), result.truncated(), diagnostics);
    }

    /**
     * Feature 272 (T046, US3) — the {@code structural_search} path. Auto-binds, then delegates to
     * {@code currentService().structuralSearchOutcome(...)} so the MCP tool and the CLI
     * {@code structural-search} verb share ONE service path (validate -> compile -> rank -> disclose ->
     * paginate). Honest freshness (not-indexed/stale) rides the outcome envelope's diagnostics.
     */
    public io.effective.retrieval.core.api.model.structural.StructuralSearchOutcome structuralSearch(
            io.effective.retrieval.core.api.model.structural.StructuralSearchRequest request) {
        return structuralPage(request).result();
    }

    public ServedSearch<io.effective.retrieval.core.api.model.structural.StructuralSearchOutcome> structuralPage(
            io.effective.retrieval.core.api.model.structural.StructuralSearchRequest request) {
        SearchBinding binding = searchBinding();
        RetrievalService selected = binding.service();
        return selected.readVerified(() -> {
            var outcome = selected.structuralSearchOutcome(request);
            RetrievalStatus status = searchStatus(selected);
            // Structural search stamps cursors from its own status read. A transient failure there
            // can produce a "not-indexed" stamp even when Lucene returns real matches.
            String generation = status.artifactGenerationId();
            if (generation != null && !generation.equals(outcome.response().generationId())) {
                throw GenerationPublication.failure(generation, "read_generation_changed", null);
            }
            return new ServedSearch<>(outcome, status, binding.key());
        });
    }

    /** Feature 292 — thin delegation so MCP and CLI share one resolve_symbol service path. */
    public io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolOutcome resolveSymbol(
            io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolRequest request) {
        ensureAutoBound();
        return currentService().resolveSymbol(request);
    }

    /** Feature 169 — thin delegation so MCP and CLI share one trace_from_entrypoint service path. */
    public io.effective.retrieval.core.runtime.trace.EntrypointTraceResult traceFromEntrypoint(
            String entrypoint, String method, RetrievalControls controls, String cursor) {
        return traceFromEntrypoint(entrypoint, method, controls, cursor, null);
    }

    /** Feature 524 (FR-004): as above, with each page fitted to {@code controls.maxResponseSize()} by {@code servedBytes}. */
    public io.effective.retrieval.core.runtime.trace.EntrypointTraceResult traceFromEntrypoint(
            String entrypoint, String method, RetrievalControls controls, String cursor,
            java.util.function.ToIntFunction<? super io.effective.retrieval.core.runtime.trace.EntrypointTraceResult>
                    servedBytes) {
        ensureAutoBound();
        io.effective.retrieval.core.runtime.trace.EntrypointTraceResult result =
                currentService().traceFromEntrypoint(entrypoint, method, controls, cursor, servedBytes);
        // Feature 524: the page was fitted to maxResponseSize before this point. The rebuild below fires only on the
        // not-indexed envelope, which carries no rows, so a fitted page with rows is never enlarged here.
        // Feature 175 (I3): the trace results NEST the diagnostic inside TraceResponseEnvelope; rebuild BOTH
        // the envelope and the outer record to inject the binding verdict (full 174 detail) in place of the
        // generic entrypoint.not_indexed.
        io.effective.retrieval.core.runtime.trace.TraceResponseEnvelope rebuilt =
                routeTraceEnvelope(result.envelope(), "entrypoint.not_indexed");
        if (rebuilt == result.envelope()) {
            return result;
        }
        return new io.effective.retrieval.core.runtime.trace.EntrypointTraceResult(rebuilt, result.candidates(),
                result.downstreamCalls(), result.tables(), result.tests());
    }

    /** Feature 169 — thin delegation so MCP and CLI share one trace_from_table service path. */
    public io.effective.retrieval.core.runtime.trace.TableTraceResult traceFromTable(
            String tableName, RetrievalControls controls, String cursor) {
        return traceFromTable(tableName, controls, cursor, null);
    }

    /** Feature 524 (FR-004): as above, with each page fitted to {@code controls.maxResponseSize()} by {@code servedBytes}. */
    public io.effective.retrieval.core.runtime.trace.TableTraceResult traceFromTable(
            String tableName, RetrievalControls controls, String cursor,
            java.util.function.ToIntFunction<? super io.effective.retrieval.core.runtime.trace.TableTraceResult>
                    servedBytes) {
        ensureAutoBound();
        io.effective.retrieval.core.runtime.trace.TableTraceResult result =
                currentService().traceFromTable(tableName, controls, cursor, servedBytes);
        io.effective.retrieval.core.runtime.trace.TraceResponseEnvelope rebuilt =
                routeTraceEnvelope(result.envelope(), "table.not_indexed");
        if (rebuilt == result.envelope()) {
            return result;
        }
        return new io.effective.retrieval.core.runtime.trace.TableTraceResult(rebuilt,
                result.statementReadersWriters(), result.entityRepositoryMappers(), result.tests());
    }

    /**
     * Feature 175 (I3): shared trace-envelope adapter. When the project is unbound after auto-bind and the
     * envelope is the not-indexed envelope ({@code freshnessState == NOT_INDEXED} AND the {@code notIndexedCode}
     * diagnostic present), rebuild the {@link io.effective.retrieval.core.runtime.trace.TraceResponseEnvelope}
     * with the binding-verdict diagnostic (full 174 detail) replacing the generic code. Returns the original
     * envelope (same reference) when no diagnosis applies.
     */
    private io.effective.retrieval.core.runtime.trace.TraceResponseEnvelope routeTraceEnvelope(
            io.effective.retrieval.core.runtime.trace.TraceResponseEnvelope envelope, String notIndexedCode) {
        UnboundDiagnosis diagnosis = unboundDiagnosisForDiagnostics(envelope.freshnessState(),
                envelope.diagnostics(), notIndexedCode);
        if (diagnosis == null) {
            return envelope;
        }
        return new io.effective.retrieval.core.runtime.trace.TraceResponseEnvelope(envelope.subject(),
                envelope.maxDepth(), envelope.maxResults(), envelope.continuation(), envelope.truncated(),
                envelope.responseConfidence(), envelope.freshnessState(),
                replaceNotIndexedDiagnostic(envelope.diagnostics(), notIndexedCode, diagnosis.diagnostic()),
                envelope.pageInfo());
    }

    /**
     * Feature 339 — the edge-type registry, exposed so response renderers can fold the negative-claim
     * posture of a query's type scope. Null when running without a runtime factory, in which case the
     * completeness block simply omits its posture key rather than guessing one.
     */
    public EdgeTypeRegistry edgeTypeRegistry() {
        ensureAutoBound();
        return runtimeFactory == null ? null : runtimeFactory.edgeTypeRegistry();
    }

    /**
     * Feature 182 — the any→any proof-trace path. Builds the {@link ExplainRelatedFormatter} over the
     * currently bound {@link RetrievalService} (auto-binding first) and the 178 {@code EdgeTypeRegistry}
     * from the runtime factory (null when running without a factory → annotations absent / registryMiss
     * unless {@code manual.}-prefixed). The formatter reuses {@code traverseWithSnapshot} (one pinned
     * snapshot per request) and emits an honest why-not when no path exists.
     */
    public ProofTrace explainRelated(ExplainRelatedRequest request) {
        ensureAutoBound();
        EdgeTypeRegistry registry = runtimeFactory == null ? null : runtimeFactory.edgeTypeRegistry();
        return new ExplainRelatedFormatter(currentService(), registry).formatTargetMode(request);
    }

    public FlowExplanationResult explainFlow(FlowExplanationQuery query) {
        ensureAutoBound();
        FlowExplanationResult result = currentService().explainFlow(query);
        // Feature 175 (FR-003/FR-006): inject the binding verdict in place of the generic flow.not_indexed.
        UnboundDiagnosis diagnosis = unboundDiagnosisForDiagnostics(result.freshnessState(),
                result.diagnostics(), "flow.not_indexed");
        if (diagnosis != null) {
            result = new FlowExplanationResult(result.entryArtifactId(), result.generationId(),
                    result.freshnessState(), result.summary(), result.steps(), result.continuation(),
                    replaceNotIndexedDiagnostic(result.diagnostics(), "flow.not_indexed", diagnosis.diagnostic()),
                    result.responseConfidence(), result.dataStoresReached());
        }
        if (activeIndexingState() == null) {
            return result;
        }
        List<Diagnostic> diagnostics = new java.util.ArrayList<>(result.diagnostics());
        diagnostics.add(indexingInProgressDiagnostic());
        return new FlowExplanationResult(result.entryArtifactId(), result.generationId(), result.freshnessState(),
                result.summary(), result.steps(), result.continuation(), diagnostics, result.responseConfidence(),
                result.dataStoresReached());
    }

    // ----------------------------------------------------------------------------------------------
    // Feature 175: shared post-auto-bind diagnosis (FR-003 / FR-006). When a read tool would otherwise
    // emit a generic *.not_indexed while no project is bound after a FAILED ensureAutoBound(), the facade
    // inspects the on-disk project set and produces the CORRECT state-specific verdict instead. The nine
    // affected read tools route their not-indexed branch through diagnoseUnbound() + a per-result-type
    // adapter, so the surfaced diagnostic is uniform across the whole read surface.
    // ----------------------------------------------------------------------------------------------

    /** Feature 175: NEW facade-level diagnostic code naming the ambiguous-multi-project not-bound state. */
    static final String MULTIPLE_INDEXED_PROJECTS = "mcp.multiple_indexed_projects";

    /**
     * Feature 175: the genuine never-indexed code — reuses the existing core {@code index.not_indexed}
     * family literal so the honest zero-on-disk state keeps the correct "has not been indexed yet" wording.
     */
    static final String GENUINE_NOT_INDEXED_CODE = "index.not_indexed";

    /**
     * Feature 175 (FR-003/FR-006): the facade-internal classification of WHY no project is bound, inspected
     * ONLY on a read tool's would-be-not-indexed branch after a failed {@link #ensureAutoBound()}.
     *
     * <ul>
     *   <li>{@code GENUINE_NOT_INDEXED} — 0 on-disk candidates (or a single NOT_INDEXED/PARTIAL/missing
     *       candidate): the project genuinely has not been indexed yet.</li>
     *   <li>{@code AMBIGUOUS_MULTI_PROJECT} — ≥2 on-disk candidates with {@code EFFECTIVE_RETRIEVAL_ROOT}
     *       unset. <b>NOT production-reachable today (C1)</b>: the production {@code autoBindCandidates}
     *       supplier yields at most one element, so this state is reachable ONLY via
     *       {@code setAutoBindCandidatesForTest}. Kept forward-compatible; not load-bearing production
     *       logic.</li>
     *   <li>{@code INCOMPATIBLE} — exactly 1 on-disk candidate whose {@code loadStoredIndex} verdict is
     *       INCOMPATIBLE (feature 174); carries 174's {@code index.incompatible_index} diagnostic VERBATIM.</li>
     *   <li>{@code NONE} — embedded/single-service mode ({@code runtimeFactory == null}): leave the base
     *       envelope unchanged.</li>
     * </ul>
     */
    enum UnboundState { GENUINE_NOT_INDEXED, AMBIGUOUS_MULTI_PROJECT, INCOMPATIBLE, PUBLICATION_INCOMPLETE, NONE }

    /**
     * Feature 175: the shared diagnosis value (D2). {@code diagnostic} is the full {@link Diagnostic} carried
     * by the seven {@code List<Diagnostic>} result types; {@code code} is the bare diagnostic CODE carried by
     * the two code-only result types ({@code traverse}/{@code tracePath}). For {@code NONE} both are null and
     * adapters leave the base envelope unchanged.
     */
    record UnboundDiagnosis(UnboundState state, Diagnostic diagnostic, String code) {
        boolean none() {
            return state == UnboundState.NONE;
        }
    }

    /**
     * Feature 175 (D1, FR-003/FR-006): inspect the on-disk project set after a FAILED auto-bind and return
     * the correct state-specific verdict. Invoked ONLY when a read tool would otherwise emit not_indexed while
     * {@code activeProjectRoot == null}. NEVER binds, NEVER throws (any exception → GENUINE_NOT_INDEXED;
     * embedded → NONE). No heavy Lucene open on the INCOMPATIBLE/non-FRESH path: {@code loadStoredIndex}
     * short-circuits at the 174 PRE-OPEN compatibility gate ({@code RetrievalService.java:465-466}) before any
     * Lucene open (I1, distinct from the idempotency cache).
     */
    UnboundDiagnosis diagnoseUnbound() {
        if (runtimeFactory == null) {
            // Embedded/single-service mode: there is no on-disk project set to diagnose; leave it unchanged.
            return new UnboundDiagnosis(UnboundState.NONE, null, null);
        }
        try {
            java.util.Optional<Path> resolved = autoBindRoot();
            if (resolved.isPresent()) {
                // A single candidate resolved (env override or the lone on-disk project). It did NOT bind
                // (caller only invokes us while unbound), so its stored index is non-FRESH: classify it.
                Path candidate = resolved.get();
                RetrievalService candidateService = boundServices().computeIfAbsent(candidate, runtimeFactory::create);
                RetrievalStatus loaded = candidateService.loadStoredIndex(candidate);
                var incomplete = loaded.diagnostics().stream()
                        .filter(d -> "index.publication_incomplete".equals(d.code())).findFirst();
                if (incomplete.isPresent()) {
                    return new UnboundDiagnosis(UnboundState.PUBLICATION_INCOMPLETE, incomplete.get(),
                            incomplete.get().code());
                }
                if ("INCOMPATIBLE".equals(loaded.freshness())) {
                    Diagnostic incompatible = incompatibleDiagnosticFrom(loaded);
                    if (incompatible != null) {
                        return new UnboundDiagnosis(UnboundState.INCOMPATIBLE, incompatible,
                                IndexDiagnosticCodes.INCOMPATIBLE_INDEX);
                    }
                }
                return genuineNotIndexedDiagnosis();
            }
            // autoBindRoot() empty: either zero candidates (genuine) or ≥2 candidates with env unset
            // (ambiguous — C1 seam-only, NOT production-reachable today).
            List<Path> candidates = autoBindCandidates.get();
            if (candidates != null && candidates.size() >= 2) {
                return ambiguousMultiProjectDiagnosis();
            }
            return genuineNotIndexedDiagnosis();
        } catch (RuntimeException ex) {
            // Best-effort: any failure degrades to the honest genuine-not-indexed verdict (never throws).
            return genuineNotIndexedDiagnosis();
        }
    }

    /** Feature 175: extract 174's structured {@code index.incompatible_index} diagnostic from a status. */
    private Diagnostic incompatibleDiagnosticFrom(RetrievalStatus loaded) {
        for (Diagnostic diagnostic : loaded.diagnostics()) {
            if (IndexDiagnosticCodes.INCOMPATIBLE_INDEX.equals(diagnostic.code())) {
                return diagnostic;
            }
        }
        return null;
    }

    /**
     * Feature 175 (FR-003): the honest genuine-not-indexed verdict — reuses the existing
     * "has not been indexed yet" wording and names {@code index_project} as the remediation. This is the
     * ONLY state that legitimately claims the project was never indexed.
     */
    private UnboundDiagnosis genuineNotIndexedDiagnosis() {
        Diagnostic diagnostic = new Diagnostic(GENUINE_NOT_INDEXED_CODE, DiagnosticSeverity.WARN,
                "The project has not been indexed yet.", List.of(), null, List.of(),
                "Call index_project with a projectRoot to index this project, then retry.",
                "not-indexed", "mcp-retrieval-facade");
        return new UnboundDiagnosis(UnboundState.GENUINE_NOT_INDEXED, diagnostic, GENUINE_NOT_INDEXED_CODE);
    }

    /**
     * Feature 175 (FR-003/FR-005, C1 seam-only): the honest ambiguous-multi-project verdict — distinct text
     * + code from genuine-not-indexed, naming {@code switch_project}. NOT production-reachable today.
     */
    private UnboundDiagnosis ambiguousMultiProjectDiagnosis() {
        Diagnostic diagnostic = new Diagnostic(MULTIPLE_INDEXED_PROJECTS, DiagnosticSeverity.WARN,
                "Multiple indexed projects are present on disk and no active project is bound.", List.of(), null,
                List.of(), "Call switch_project with the projectRoot you want to read to select one.",
                "not-indexed", "mcp-retrieval-facade");
        return new UnboundDiagnosis(UnboundState.AMBIGUOUS_MULTI_PROJECT, diagnostic, MULTIPLE_INDEXED_PROJECTS);
    }

    /** Feature 175: code-only result types carry these input-validation codes (orthogonal to binding). */
    private static final List<String> CODE_INPUT_VALIDATION = List.of("traverse.invalid_artifact_id",
            "trace.invalid_artifact_id");

    /**
     * Feature 175 (I2): the per-type detection predicate for the code-only carriers
     * ({@code traverse}/{@code tracePath}). The diagnosis is computed ONLY when {@code activeProjectRoot ==
     * null} AND the result is the not-indexed result: {@code freshness == NOT_INDEXED} AND the result is NOT
     * an input-validation result (FR-008 orthogonality — an invalid-id result must NOT be masked). An
     * empty-but-FRESH result is FRESH, so it never trips (T019a). NOTE: the unbound BASE service is unwired,
     * so its not-indexed traverse carries EMPTY codes (not {@code retrieval.not_indexed}); we therefore key
     * on the freshness state, not the presence of a specific code. Returns null when no diagnosis applies.
     */
    private UnboundDiagnosis unboundDiagnosisFor(String freshness, List<String> codes) {
        if (activeProjectRoot != null || !"NOT_INDEXED".equals(freshness)
                || codes.stream().anyMatch(CODE_INPUT_VALIDATION::contains)) {
            return null;
        }
        UnboundDiagnosis diagnosis = diagnoseUnbound();
        return diagnosis.none() ? null : diagnosis;
    }

    /**
     * Feature 175: surface the binding-verdict CODE on a code-only carrier — replace any
     * {@code retrieval.not_indexed} code, or (when the unwired base emitted no code at all) append it.
     */
    private List<String> replaceNotIndexedCode(List<String> codes, String replacement) {
        List<String> result = new java.util.ArrayList<>(codes.size());
        boolean replaced = false;
        for (String code : codes) {
            if ("retrieval.not_indexed".equals(code)) {
                result.add(replacement);
                replaced = true;
            } else {
                result.add(code);
            }
        }
        if (!replaced) {
            result.add(replacement);
        }
        return result;
    }

    /**
     * Feature 175 (I2): the per-type detection predicate for the full-{@code Diagnostic} carriers whose
     * not-indexed branch keys on a {@code GenerationFreshnessState.NOT_INDEXED} freshness state + a
     * {@code *.not_indexed} diagnostic code. Returns the diagnosis (with the code's diagnostic replaced) or
     * null when no diagnosis applies (bound, embedded, or a genuinely-empty FRESH result).
     */
    private UnboundDiagnosis unboundDiagnosisForDiagnostics(
            io.effective.retrieval.core.api.model.GenerationFreshnessState freshnessState,
            List<Diagnostic> diagnostics, String notIndexedCode) {
        if (activeProjectRoot != null
                || freshnessState != io.effective.retrieval.core.api.model.GenerationFreshnessState.NOT_INDEXED
                || diagnostics.stream().noneMatch(d -> notIndexedCode.equals(d.code()))) {
            return null;
        }
        UnboundDiagnosis diagnosis = diagnoseUnbound();
        return diagnosis.none() ? null : diagnosis;
    }

    /** Feature 175: replace the {@code notIndexedCode} {@link Diagnostic} with the binding-verdict diagnostic. */
    private List<Diagnostic> replaceNotIndexedDiagnostic(List<Diagnostic> diagnostics, String notIndexedCode,
            Diagnostic replacement) {
        List<Diagnostic> result = new java.util.ArrayList<>(diagnostics.size());
        for (Diagnostic diagnostic : diagnostics) {
            result.add(notIndexedCode.equals(diagnostic.code()) ? replacement : diagnostic);
        }
        return result;
    }

    /**
     * Feature 383: the cache, built on first use.
     *
     * <p>The release callback is {@link RetrievalService#release()} — <b>the single line that makes
     * this feature do anything</b>. Without it the cache would evict correctly, report the right
     * resident keys, and still leak every Lucene directory, cached reader and mapped segment, since
     * dropping a reference reclaims the heap but not what Lucene 10 maps through a shared arena.
     *
     * <p>The protection predicate normalizes BOTH of its sources. The cache normalizes its keys,
     * while {@link #bindActiveService} may store an un-normalized {@code activeProjectRoot};
     * comparing them raw would leave the active project — the single most important entry —
     * quietly evictable.
     */
    private BoundProjectServiceCache boundServices() {
        BoundProjectServiceCache local = boundServices;
        if (local != null) {
            return local;
        }
        synchronized (bindLock) {
            if (boundServices == null) {
                boundServices = new BoundProjectServiceCache(resolveBoundProjectCapacity(),
                        this::isProjectInUse, RetrievalService::release);
            }
            return boundServices;
        }
    }

    /**
     * Feature 383 test seam: the raw {@code ER_MCP_BOUND_PROJECT_CAPACITY} value.
     *
     * <p>An injectable supplier rather than a test-only copy of the resolution, for the reason the
     * final review had to point out twice on this feature: a test-only duplicate of production
     * logic is a guard that cannot fail. The earlier {@code resolveBoundProjectCapacityForTest}
     * re-implemented resolve-and-log, so a {@code System.out.println} added to the real
     * {@link #resolveBoundProjectCapacity()} left the stdout test green — exactly the defect the
     * same review round had just fixed in {@code runIndexForTest}. This seam changes only the
     * INPUT; the method under test is the production one. Mirrors {@code setAutoBindEnvForTest}.
     */
    private java.util.function.Supplier<String> boundProjectCapacityEnv =
            () -> System.getenv(BoundProjectCapacity.ENV_VAR);

    void setBoundProjectCapacityEnvForTest(java.util.function.Supplier<String> env) {
        this.boundProjectCapacityEnv = env == null ? () -> null : env;
        this.boundServices = null;
    }

    /**
     * Feature 383 (FR-003): the dispatch thread has finished a tool call and is no longer using
     * whatever service it looked up.
     *
     * <p><b>Why this exists rather than a {@code finally} at each read site.</b> Thirteen of the
     * sixteen cache lookups are read paths that take a service, use it, and return; only
     * {@code switchProject}, {@code ensureAutoBound} and {@code runIndex} own an explicit window
     * with a {@code finally}. Without this the dispatch thread's LAST lookup stayed protected until
     * its next one — and a protected entry cannot be evicted, so a completed
     * {@code manage_project_index inspect} could hold a slot while a background index bound another
     * project, pushing occupancy to three ~1 GB services on a 4 GB heap. That is arm A's death
     * configuration reached by a different route.
     *
     * <p>Wired once, at the gateway's tool-dispatch boundary, which is the real "the operation
     * ended" event — rather than thirteen times, where the next added call site would forget it.
     */
    public void releaseCallScopedBinding() {
        BoundProjectServiceCache local = boundServices;
        if (local != null) {
            local.releaseHandedOut();
        }
    }

    private int resolveBoundProjectCapacity() {
        int override = boundProjectCapacityOverrideForTest;
        if (override > 0) {
            return override;
        }
        BoundProjectCapacity.Resolved resolved = BoundProjectCapacity.resolve(
                boundProjectCapacityEnv.get(), Runtime.getRuntime().maxMemory());
        // FR-007: the diagnostic goes to JUL, whose sink is stderr. It MUST NOT reach stdout —
        // this process speaks JSON-RPC over stdio, and one unframed line corrupts the transport for
        // every later call on the connection. Pinned by BoundProjectEvictionFacadeTest, which
        // captures System.out across this very method.
        resolved.rejection().ifPresent(LOG::warning);
        return resolved.capacity();
    }

    /**
     * Feature 383 (FR-003): may this root be evicted? Takes no monitor — see {@link #indexingRoots}.
     *
     * <p><b>This predicate is not the whole protection set.</b> "A caller already holds this
     * service" is covered inside the cache itself, by its hand-out record — not here, and NOT by
     * the serialized-dispatch argument an earlier version of this comment gave, which was wrong:
     * the index thread is pinned as a victim but is free to act as an evictor. Deleting the cache's
     * hand-out record on the strength of this comment would reopen that race.
     */
    private boolean isProjectInUse(Path root) {
        // `activeProjectRoot` is VOLATILE (declared above, and was before this feature), so the
        // write in switchProject/bindActiveService happens-before this read on the evicting thread
        // — no lock is needed and none is taken. Stated here because a diff-scoped reviewer cannot
        // see the declaration and has twice read this as an unpublished field. What volatile does
        // NOT remove is the logical race it looks like: the evictor can legitimately read the OLD
        // active root before switchProject writes the new one. That window is real, it is exactly
        // switchProject's loadStoredIndex, and it is closed by the cache's hand-out record — not
        // by any memory barrier.
        Path active = activeProjectRoot;
        if (active != null && normalizeRoot(active).equals(root)) {
            return true;
        }
        return indexingRoots.contains(root);
    }

    private static Path normalizeRoot(Path root) {
        return root.toAbsolutePath().normalize();
    }

    byte[] incomingEvidence(String rootHash, String generation, List<String> ids, String relation) {
        RetrievalService selected;
        synchronized (bindLock) {
            if (activeProjectRoot == null || runtimeFactory == null) {
                throw new IllegalArgumentException("evidence_unavailable");
            }
            selected = boundServices().computeIfAbsent(activeProjectRoot, runtimeFactory::create);
        }
        return selected.incomingEvidence(rootHash, generation, ids, relation);
    }

    private RetrievalService currentService() {
        return activeService == null ? service : activeService;
    }

    private RetrievalService bindActiveService(Path root) {
        synchronized (bindLock) {
            activeService = boundServices().computeIfAbsent(root, runtimeFactory::create);
            activeProjectRoot = root;
            return activeService;
        }
    }

    /**
     * Feature 107 (FR-001/FR-002/FR-003/FR-004): best-effort auto-bind on the first read while no active
     * project is bound. Resolves a root from {@code EFFECTIVE_RETRIEVAL_ROOT} (or the lone resolvable
     * on-disk project), creates/loads its service, and binds it ONLY if the stored index
     * {@linkplain CoverageVerdictEvaluator#loadedSuccessfully(String) loaded successfully}.
     * No-op when there is no {@code runtimeFactory} (embedded/test single-service mode), when
     * an in-session {@code index_project} already bound a project, or when nothing resolves. NEVER throws:
     * any failure leaves the facade unbound so the read tool returns its normal {@code not-indexed} envelope.
     * Thread-safe: the unbound→bound transition is guarded so concurrent first reads cannot tear the binding
     * or double-load.
     *
     * <p><b>Feature 345 (final-review round 2, C1).</b> This is the bind route production actually uses:
     * at the DEFAULT (Core) tool tier neither {@code manage_project_index} nor {@code switch_project} is
     * registered, so an agent launched with {@code EFFECTIVE_RETRIEVAL_ROOT} reaches its index through
     * auto-bind and nothing else. Round 1 widened the explicit-bind gates and left this one on
     * {@code "FRESH".equals(...)}, which made an {@code INVALID} generation PERMANENTLY unreachable over
     * default-tier MCP: measured on the shipped jar, the same session's connect-time {@code instructions}
     * correctly announced the coverage violation while {@code traverse} answered {@code index.not_indexed},
     * {@code search_artifacts} answered <i>"No usable index for this project"</i>, {@code get_architecture}
     * answered {@code architecture.not_indexed} and {@code impact} answered {@code NOT_INDEXED} — about a
     * project that had just been indexed. The gate therefore routes through the same shared predicate as
     * every other load/bind gate; {@code InvalidGenerationIsBindableMcpTest} drives THIS route on the
     * production {@code withRuntimeFactory} wiring, because the embedded single-service constructor
     * returns at the fast-path line above and can observe nothing here.
     */
    private void ensureAutoBound() {
        // Fast path (no lock): already bound (in-session index_project, a prior auto-bind, or
        // switch_project) or no factory to create a service with → nothing to do.
        if (activeProjectRoot != null || runtimeFactory == null) {
            return;
        }
        synchronized (bindLock) {
            if (activeProjectRoot != null) {
                return; // Lost the race; another thread bound it.
            }
            try {
                Path root = autoBindRoot().orElse(null);
                if (root == null) {
                    return;
                }
                RetrievalService candidate = boundServices().computeIfAbsent(root, runtimeFactory::create);
                RetrievalStatus loaded = candidate.loadStoredIndex(root);
                if (!loadedSuccessfully(loaded)) {
                    return;
                }
                activeService = candidate;
                activeProjectRoot = root;
            } catch (RuntimeException ignored) {
                // Best-effort: leave the facade unbound; the read tool returns its normal envelope.
            } finally {
                boundServices().releaseHandedOut(); // the auto-bind window closes here
            }
        }
    }

    /**
     * Resolves the auto-bind root with the SAME semantics the CLI uses
     * ({@code RetrievalCliFacade.resolveReadRoot}): an {@code EFFECTIVE_RETRIEVAL_ROOT} override
     * (absolute-normalized), else — when the env var is unset/blank — the single resolvable on-disk project.
     * Zero or more-than-one resolvable projects → empty (no implicit choice across projects; the agent must
     * call {@code switch_project}).
     */
    private java.util.Optional<Path> autoBindRoot() {
        String override = autoBindEnv.get();
        if (override != null && !override.isBlank()) {
            return java.util.Optional.of(Path.of(override).toAbsolutePath().normalize());
        }
        List<Path> candidates = autoBindCandidates.get();
        if (candidates == null || candidates.size() != 1) {
            return java.util.Optional.empty();
        }
        return java.util.Optional.of(candidates.get(0).toAbsolutePath().normalize());
    }

    /**
     * Default lone-project candidate when {@code EFFECTIVE_RETRIEVAL_ROOT} is unset: the CLI-style working
     * directory, but ONLY when it actually carries a stored index manifest (so an arbitrary launch
     * directory does not bind a non-project). Returns an empty list otherwise → no auto-bind.
     */
    private List<Path> defaultWorkingDirCandidate() {
        try {
            Path workingDir = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
            if (GenerationPublication.hasReceipt(workingDir)
                    || manifestStore.load(IndexingCoordinator.manifestPath(workingDir)).isPresent()) {
                return List.of(workingDir);
            }
        } catch (RuntimeException ignored) {
            // Fall through to no candidate.
        }
        return List.of();
    }

    // Test seams (package-private): inject the EFFECTIVE_RETRIEVAL_ROOT value and the on-disk
    // candidate-project set without mutating process env, so auto-bind edges are deterministically tested.
    void setAutoBindEnvForTest(java.util.function.Supplier<String> env) {
        this.autoBindEnv = env == null ? () -> null : env;
    }

    void setAutoBindCandidatesForTest(java.util.function.Supplier<List<Path>> candidates) {
        this.autoBindCandidates = candidates == null ? List::of : candidates;
    }

    /**
     * Feature 383 test seam: pin the capacity so eviction tests do not depend on the heap the build
     * happens to run under. Takes effect only before the cache is first used, which every test that
     * calls it does in its arrange phase.
     */
    void setBoundProjectCapacityForTest(int capacity) {
        this.boundProjectCapacityOverrideForTest = capacity;
        this.boundServices = null;
    }

    /** Feature 383 test seam: roots currently resident in the bound-project cache, eldest first. */
    List<Path> boundProjectKeysForTest() {
        BoundProjectServiceCache local = boundServices;
        return local == null ? List.of() : local.liveKeys();
    }

    /**
     * Feature 383 test seam: is this root pinned SPECIFICALLY by an in-flight index job?
     *
     * <p>Separate from {@link #isProjectInUseForTest} because the combined predicate cannot tell
     * the two pin sources apart, and inspecting a project auto-binds it — so a test asserting "the
     * index pin was released" against the combined predicate reads the ACTIVE-project pin instead
     * and fails for a reason that has nothing to do with the claim.
     */
    boolean isIndexingForTest(Path root) {
        return indexingRoots.contains(normalizeRoot(root));
    }

    /** Feature 383 test seam: is this root pinned against eviction right now? */
    boolean isProjectInUseForTest(Path root) {
        return isProjectInUse(normalizeRoot(root));
    }

    /**
     * Feature 383 test seam: observe the PRODUCTION pin window.
     *
     * <p>The first version of this seam duplicated {@code runIndex}'s
     * {@code indexingRoots.add} / {@code finally remove} into a test-only method. That is a guard
     * that cannot fail: deleting the pin from {@code runIndex} altogether left the test green,
     * because the test was exercising its own copy. This hook is invoked from inside the real
     * {@link #runIndex}, between the pin and the index work, so the assertion rides the production
     * path or does not run at all.
     */
    private volatile Runnable indexPinObserverForTest;

    void setIndexPinObserverForTest(Runnable observer) {
        this.indexPinObserverForTest = observer;
    }

    /**
     * Feature 316 test accessor, with a meaning feature 383 changed: how many services are
     * RESIDENT, not how many have been constructed.
     *
     * <p>Under the old unbounded map those were the same number. They are not any more, and the
     * distinction matters to feature 316's use of this seam: a count of zero after a connect-time
     * read is still exactly the proof it was — the read neither bound nor opened a snapshot,
     * because nothing became resident. Anyone wanting constructions instead wants
     * {@code BoundProjectServiceCache.constructionCount()}.
     */
    int boundServiceCountForTest() {
        return boundServices == null ? 0 : boundServices.size();
    }

    /**
     * Feature 316 test accessor: whether this facade has the async coordinator. Connect-time status
     * takes a different (embedded single-service) path without one, so which arm production uses is
     * pinned rather than assumed.
     */
    boolean hasAsyncCoordinatorForTest() {
        return asyncCoordinator != null;
    }

    // Test accessor: the currently bound active root (null when unbound).
    Path activeProjectRootForTest() {
        return activeProjectRoot;
    }

    /**
     * Feature 179: the active project-root/binding key (FR-012/FR-032) — the stable string MADD
     * stores on a cache entry at mint and compares at handle-read time to detect a project switch.
     * Returns {@code "unbound"} when no project is bound (so handles minted while bound go stale
     * when the project unbinds).
     */
    public String bindingKey() {
        Path root = activeProjectRoot;
        return root == null ? "unbound" : root.toString();
    }

    /**
     * Feature 265 (FR-007/FR-010): the active/auto-bound project root, mirroring the
     * {@code manage_project_index action=inspect} no-arg seam ({@code indexStatus()} →
     * {@code ensureAutoBound()}). Best-effort binds (env override / lone working-dir manifest) and
     * returns the bound root, or {@code null} when nothing is bindable. Never throws. The only public
     * accessor that exposes the resolved root (vs the String {@link #bindingKey()} or the test-only
     * {@link #activeProjectRootForTest()}); used by {@code quality_report} to inherit a bound project
     * when {@code projectRoot} is omitted.
     */
    public Path activeRoot() {
        ensureAutoBound();
        return activeProjectRoot;
    }

    private AsyncIndexJobState activeIndexingState() {
        return activeIndexingState(activeProjectRoot);
    }

    private AsyncIndexJobState activeIndexingState(Path root) {
        if (asyncCoordinator == null || root == null) {
            return null;
        }
        AsyncIndexJobState state = asyncCoordinator.status(root);
        return state.state() == AsyncIndexState.ACCEPTED || state.state() == AsyncIndexState.RUNNING ? state : null;
    }

    private AgentNavigationResponse<RankedResult> indexingInProgressResponse() {
        return new AgentNavigationResponse<>("not-indexed", List.of(), "0 ranked result(s)", List.of(),
                false, 2, null, List.of("index.indexing_in_progress"),
                ResponseConfidenceCalculator.fromRankedResults(List.of()));
    }

    private AgentNavigationResponse<RankedResult> withIndexingDiagnostic(
            AgentNavigationResponse<RankedResult> response
    ) {
        List<String> diagnostics = new java.util.ArrayList<>(response.diagnostics());
        if (!diagnostics.contains("index.indexing_in_progress")) {
            diagnostics.add("index.indexing_in_progress");
        }
        // Feature 351 (FR-016/RC-003): same carry-through as withBindingVerdict above. NOTE the null
        // pageInfo: this rebuild has always dropped it (the 10-arg overload it used did) -- that is
        // PRE-EXISTING and deliberately left alone here; fixing it would change a shipped payload under
        // cover of another change, and it is recorded as a residual instead. Feature 516 carries
        // queryGrounding through rebuiltWith, so 507's marker survives an indexing job.
        return rebuiltWith(response, diagnostics, null);
    }

    private AsyncIndexingCoordinator.IndexResult runIndex(Path projectRoot, boolean force,
                                                          IndexWriterLock.LockHandle owner) {
        // Feature 383 (FR-003): pin BEFORE any index work begins, so no concurrent bind can drain
        // this root out from under a job that has already started. The finally is what keeps the
        // pin from outliving the job and permanently shrinking the cache's usable capacity.
        Path pinned = normalizeRoot(projectRoot);
        indexingRoots.add(pinned);
        try {
            Runnable observer = indexPinObserverForTest;
            if (observer != null) {
                observer.run();
            }
            return runIndexPinned(projectRoot, force, owner);
        } finally {
            indexingRoots.remove(pinned);
            // And release this thread's hand-out record. Without it the index thread keeps its last
            // root pinned for as long as it lives: one completed reindex would permanently reserve
            // a slot, and at the capacity of 2 a 4 GB heap derives that leaves ONE usable slot, so
            // alternating between two projects would reconstruct on every switch.
            boundServices().releaseHandedOut();
        }
    }

    private AsyncIndexingCoordinator.IndexResult runIndexPinned(Path projectRoot, boolean force,
                                                                IndexWriterLock.LockHandle owner) {
        if (indexExecution == io.effective.retrieval.mcp.index.IndexExecution.CHILD) {
            return withRunPremiseWarnings(projectRoot, force, runIndexInChild(projectRoot, force, owner));
        }
        RetrievalService indexService = boundServices().computeIfAbsent(projectRoot, runtimeFactory::create);
        RetrievalStatus status = indexService.indexProjectOwned(projectRoot, force, owner);
        return withRunPremiseWarnings(projectRoot, force, indexResultOf(status));
    }

    /**
     * Feature 532 (plan D2): the one {@code refreshSucceeded} rule, shared by the in-process runner and the reindex
     * child so the two cannot drift. The 194 guard warnings are not part of it: they never carry either failing
     * code, and the server adds them once, for both modes ({@link #withRunPremiseWarnings}).
     */
    public static AsyncIndexingCoordinator.IndexResult indexResultOf(RetrievalStatus status) {
        List<Diagnostic> diagnostics = status.diagnostics();
        return new AsyncIndexingCoordinator.IndexResult(status.artifactGenerationId(), status.graphGenerationId(),
                diagnostics, status.validationSummary(), status.artifactGenerationId() != null
                        && !"FAILED".equals(status.freshness())
                        && diagnostics.stream().noneMatch(d -> "index.artifact_extraction_incomplete".equals(d.code())
                                || IndexDiagnosticCodes.SHRINK_REFUSED.equals(d.code())));
    }

    private static AsyncIndexingCoordinator.IndexResult withRunPremiseWarnings(Path projectRoot, boolean force,
            AsyncIndexingCoordinator.IndexResult result) {
        // Feature 194 (FR-007/FR-009, D4): re-evaluate the guard (one rule set, deterministic per
        // filesystem state) so its run-premise WARNs ride the TERMINAL job state and every later
        // inspect — the transient ACCEPTED response is left untouched. The guard cannot refuse here:
        // indexProject only submits after a Proceed verdict, and runJob runs under the writer lock.
        ProjectRootGuard.Verdict verdict =
                ProjectRootGuard.evaluate(projectRoot.toAbsolutePath().normalize(), force);
        if (!(verdict instanceof ProjectRootGuard.Proceed proceed) || proceed.warnings().isEmpty()) {
            return result;
        }
        List<Diagnostic> merged = new java.util.ArrayList<>(proceed.warnings());
        merged.addAll(result.diagnostics());
        return new AsyncIndexingCoordinator.IndexResult(result.artifactGenerationId(), result.graphGenerationId(),
                merged, result.validationSummary(), result.refreshSucceeded());
    }

    /**
     * Feature 532 (plan D7, D8): run the reindex in a child JVM while this job keeps the writer lock. A child that
     * leaves no readable result becomes one coded {@link IndexAttemptFailure}; an {@code ATTEMPT_FAILED} result is
     * rethrown with its own diagnostics, exactly as the in-process runner would have thrown them.
     */
    private AsyncIndexingCoordinator.IndexResult runIndexInChild(Path projectRoot, boolean force,
            IndexWriterLock.LockHandle owner) {
        Path root = projectRoot.toAbsolutePath().normalize();
        owner.requireRoot(root);
        // The coordinator saved this job's RUNNING record before dispatching it, and we hold the writer lock, so
        // the record on disk is ours: its id names the child's result and log files.
        String jobId = new AsyncIndexJobStore().load(root).map(AsyncIndexJobState::jobId)
                .orElseThrow(() -> new IllegalStateException("no recorded job for the child"));
        String servedGeneration = GenerationPublication.inspect(root).generation();
        io.effective.retrieval.mcp.index.ChildExit exit = childLauncher.launch(root, jobId, force);
        Runnable observer = afterChildExitObserverForTest;
        if (observer != null) {
            observer.run();
        }
        Optional<io.effective.retrieval.mcp.index.ChildCause> cause =
                io.effective.retrieval.mcp.index.ChildOutcomeClassifier.classify(exit);
        if (cause.isPresent()) {
            // The log stays (its path is in the diagnostic) until the next job of this root clears it (D11).
            throw new IndexAttemptFailure(io.effective.retrieval.mcp.index.ChildOutcomeClassifier
                    .diagnostic(cause.get(), exit, servedGeneration));
        }
        io.effective.retrieval.mcp.index.IndexChildResult result = exit.result().result();
        deleteQuietly(io.effective.retrieval.mcp.index.ChildIndexLauncher.resultPath(root, jobId));
        if (result.outcome() == io.effective.retrieval.mcp.index.IndexChildResult.Outcome.ATTEMPT_FAILED) {
            throw IndexAttemptFailure.of(result.diagnostics());
        }
        // D7: load the child's generation while this job still holds the lock, so tools answer from it without a
        // bind. A failed load leaves the result standing: the generation is published, exactly as an in-process
        // run's would be, and the failure surfaces where load failures surface today (FR-017).
        RetrievalService indexService = boundServices().computeIfAbsent(projectRoot, runtimeFactory::create);
        try {
            indexService.loadStoredIndex(root);
        } catch (RuntimeException ex) {
            LOG.log(java.util.logging.Level.WARNING, "loading the reindex child's generation failed", ex);
        }
        deleteQuietly(io.effective.retrieval.mcp.index.ChildIndexLauncher.logPath(root, jobId));
        return new AsyncIndexingCoordinator.IndexResult(result.artifactGenerationId(), result.graphGenerationId(),
                result.diagnostics(), result.validationSummary(), result.refreshSucceeded());
    }

    private static void deleteQuietly(Path file) {
        try {
            java.nio.file.Files.deleteIfExists(file);
        } catch (java.io.IOException ex) {
            LOG.log(java.util.logging.Level.FINE, "could not delete " + file, ex);
        }
    }

    /**
     * Feature 194 (FR-007, D4): prepends guard WARNs (rule order) onto a returned status; the
     * zero-warning path returns the status unchanged (byte-identity on marker-rich roots — FR-010).
     */
    private static RetrievalStatus withGuardWarnings(RetrievalStatus status, List<Diagnostic> guardWarnings) {
        if (guardWarnings.isEmpty()) {
            return status;
        }
        List<Diagnostic> merged = new java.util.ArrayList<>(guardWarnings);
        merged.addAll(status.diagnostics());
        // Feature 345: this REBUILDS the record component by component, so a component omitted here is
        // silently dropped — the 332-class defect. completeness and censusSummary must ride through.
        return new RetrievalStatus(status.artifactGenerationId(), status.graphGenerationId(),
                status.freshness(), merged, status.state(), status.projectRoot(), status.jobId(),
                status.requestedAt(), status.startedAt(), status.completedAt(), status.queuePosition(),
                status.timeInStateSeconds(), status.validationSummary(), status.completeness(),
                status.censusSummary());
    }

    /**
     * Feature 345 (T059, FR-038 / FR-032) — a generation the loader opened SUCCESSFULLY, including one
     * the coverage verdict demoted.
     *
     * <p>Every call site treats "not readable" as a load failure and maps it to
     * {@code INCOMPATIBLE} ("the on-disk index cannot be read") or to {@code NOT_INDEXED} ("index this
     * project before switching to it"). For {@code INVALID} both are false statements about a
     * generation that opened, bound, and is perfectly readable; it is merely incomplete. FR-032's rule
     * is publish-with-a-label rather than refuse, and FR-038 requires the aggregate to survive every
     * terminal gate on the way to the wire.
     *
     * <p>Delegates to {@link CoverageVerdictEvaluator#loadedSuccessfully(String)} — the shared
     * predicate — rather than restating it. The final review's C1 was exactly a restated predicate
     * widened at two sites and missed at the rest.
     */
    private static boolean loadedSuccessfully(RetrievalStatus loaded) {
        return CoverageVerdictEvaluator.loadedSuccessfully(loaded.freshness())
                || GenerationPublication.readableSurvivors(loaded);
    }

    /**
     * Feature 345 (T059, FR-038) — reconciles a TERMINAL async job envelope with the coverage verdict of
     * the generation it produced.
     *
     * <p>{@link #toStatus} maps {@code SUCCEEDED}/{@code REUSED} to {@code "FRESH"} from the JOB's
     * outcome alone, and it is right about the job: the run finished. It is the fourth serve-time status
     * construction and the only one that never looks at the generation. Left alone, an agent that polls
     * {@code manage_project_index} on the production wiring is told {@code FRESH} for a generation the
     * other three constructions call {@code INVALID}, and is told nothing at all about completeness.
     *
     * <p>Deliberately NOT applied to an in-flight envelope: an {@code ACCEPTED}/{@code RUNNING} job has
     * not finished measuring anything, so its completeness stays {@code UNKNOWN} (FR-018 / FR-023).
     * Best-effort — an absent or unreadable manifest returns the input unchanged rather than fabricating
     * a verdict.
     */
    private RetrievalStatus withOnDiskCoverage(RetrievalStatus status, Path normalizedRoot) {
        if (status == null || normalizedRoot == null
                || !("SUCCEEDED".equals(status.state()) || "REUSED".equals(status.state()))) {
            return status;
        }
        IndexingManifest manifest;
        try {
            manifest = manifestStore.load(IndexingCoordinator.manifestPath(normalizedRoot)).orElse(null);
        } catch (RuntimeException ex) {
            return status;
        }
        if (manifest == null || !manifest.generationId().equals(status.artifactGenerationId())) {
            return status;
        }
        io.effective.retrieval.core.runtime.index.CoverageVerdictEvaluator.Verdict verdict =
                io.effective.retrieval.core.runtime.index.CoverageVerdictEvaluator.evaluate(manifest);
        // Suppression is keyed on the observation's IDENTITY — its code AND the extractor it is about —
        // never on the code alone. It has to suppress something: an async job state persists the
        // diagnostics indexProject returned, and those already include this same overlay
        // (RetrievalService.status/indexProject -> McpRetrievalFacade.runIndex), so re-evaluating the
        // manifest here would publish every coverage diagnostic twice. But index.coverage_empty_extractor
        // is emitted ONE PER EXTRACTOR (FR-009), and a by-code test — run against the ACCUMULATING list,
        // so the roster's second row was compared with the first row just added — collapsed a
        // two-extractor roster to one. RetrievalService.status() and ManifestStatusReader.manifestDerived
        // both keep all of them; on the REUSED submit path, whose record carries no diagnostics of its
        // own (AsyncIndexingCoordinator.java:98), this surface described the same generation with one.
        List<Diagnostic> diagnostics = new java.util.ArrayList<>(status.diagnostics());
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (Diagnostic existing : diagnostics) {
            seen.add(diagnosticIdentity(existing));
        }
        for (Diagnostic diagnostic : verdict.diagnostics()) {
            if (seen.add(diagnosticIdentity(diagnostic))) {
                diagnostics.add(diagnostic);
            }
        }
        return new RetrievalStatus(status.artifactGenerationId(), status.graphGenerationId(),
                io.effective.retrieval.core.runtime.index.CoverageVerdictEvaluator
                        .aggregate(status.freshness(), verdict), diagnostics,
                status.state(), status.projectRoot(), status.jobId(), status.requestedAt(),
                status.startedAt(), status.completedAt(), status.queuePosition(),
                status.timeInStateSeconds(), status.validationSummary(), verdict.completeness(),
                verdict.censusSummary());
    }

    /**
     * Feature 345 (diff-gate Optional 1): what makes two coverage diagnostics the SAME observation.
     *
     * <p>The code plus the extractor the row is about. The per-generation verdicts
     * ({@code index.coverage_violation}, {@code index.census_missing}, {@code index.honest_zero}) carry no
     * {@code pluginId} in their details and so are still keyed by code alone — exactly one per
     * generation. {@code index.coverage_empty_extractor} carries one, so a roster of empty extractors
     * survives as a roster.
     */
    private static String diagnosticIdentity(Diagnostic diagnostic) {
        Object pluginId = diagnostic.details() == null ? null
                : diagnostic.details().get(
                        io.effective.retrieval.core.api.model.IndexDiagnosticCodes.COVERAGE_DETAIL_PLUGIN_ID);
        return pluginId == null ? diagnostic.code() : diagnostic.code() + '\0' + pluginId;
    }

    private RetrievalStatus toStatus(AsyncIndexJobState state) {
        String freshness = switch (state.state()) {
            case ACCEPTED, RUNNING -> "INDEXING";
            case SUCCEEDED, REUSED -> "FRESH";
            case FAILED -> "FAILED";
            case STALE_LOCK -> "STALE";
            case INCOMPATIBLE -> "INCOMPATIBLE";
            case NOT_INDEXED -> "NOT_INDEXED";
        };
        return RetrievalStatus.async(state.state().name(), state.projectRoot(), state.jobId(),
                state.artifactGenerationId(), state.graphGenerationId(), freshness, state.requestedAt(),
                state.startedAt(), state.completedAt(), state.queuePosition(), state.timeInStateSeconds(),
                state.diagnostics(), state.validationSummary());
    }

    /**
     * Feature 104 US1: reconcile an async-job-derived status with the ACTIVE on-disk manifest generation
     * (what search/cluster read). When a CLI-style reindex has rewritten the on-disk manifest to a newer
     * generation than the in-memory async job, report the active generation as the authoritative
     * artifact/graph generation and append one {@code index.generation_mismatch} WARN carrying BOTH
     * generations + the job id — never silently report the stale async generation. Best-effort and
     * side-effect-free: an absent/unreadable manifest, or an agreeing generation, returns the input
     * status unchanged (no fabricated mismatch).
     */
    private RetrievalStatus reconcileWithActiveGeneration(RetrievalStatus asyncStatus, Path normalizedRoot) {
        var publication = GenerationPublication.inspect(normalizedRoot);
        if (publication.incomplete()) {
            var unavailable = GenerationPublication.unavailable(normalizedRoot, publication);
            List<Diagnostic> diagnostics = new java.util.ArrayList<>(asyncStatus.diagnostics());
            if (diagnostics.stream().noneMatch(d -> "index.publication_incomplete".equals(d.code()))) {
                diagnostics.addAll(unavailable.diagnostics());
            }
            return RetrievalStatus.async(
                    List.of("SUCCEEDED", "REUSED").contains(asyncStatus.state()) ? "FAILED" : asyncStatus.state(),
                    asyncStatus.projectRoot(), asyncStatus.jobId(), null, null, unavailable.freshness(), asyncStatus.requestedAt(), asyncStatus.startedAt(),
                    asyncStatus.completedAt(), asyncStatus.queuePosition(),
                    asyncStatus.timeInStateSeconds() == null ? 0L : asyncStatus.timeInStateSeconds(),
                    diagnostics, null);
        }
        String activeGeneration = publication.generation();
        if (activeGeneration == null || activeGeneration.equals(asyncStatus.artifactGenerationId())) {
            return asyncStatus;
        }
        List<Diagnostic> diagnostics = new java.util.ArrayList<>(asyncStatus.diagnostics());
        diagnostics.add(generationMismatchDiagnostic(activeGeneration, asyncStatus.artifactGenerationId(),
                asyncStatus.jobId()));
        String freshness = asyncStatus.freshness();
        if (List.of("FAILED", "STALE_LOCK").contains(asyncStatus.state())) {
            freshness = statusReader.manifestDerived(normalizedRoot, null, null)
                    .filter(status -> activeGeneration.equals(status.artifactGenerationId()))
                    .map(RetrievalStatus::freshness).orElse(freshness);
        }
        return RetrievalStatus.async(asyncStatus.state(), asyncStatus.projectRoot(), asyncStatus.jobId(),
                activeGeneration, activeGeneration, freshness, asyncStatus.requestedAt(),
                asyncStatus.startedAt(), asyncStatus.completedAt(), asyncStatus.queuePosition(),
                asyncStatus.timeInStateSeconds() == null ? 0L : asyncStatus.timeInStateSeconds(),
                diagnostics, asyncStatus.validationSummary());
    }

    private Diagnostic generationMismatchDiagnostic(String activeGeneration, String asyncGeneration,
            String jobId) {
        return new Diagnostic(IndexDiagnosticCodes.GENERATION_MISMATCH, DiagnosticSeverity.WARN,
                "Active on-disk index generation " + activeGeneration + " differs from the last requested "
                        + "async index job generation " + asyncGeneration + " (jobId " + jobId + "); "
                        + "search and cluster use the active generation.",
                List.of(), null, List.of(),
                "The on-disk index was re-indexed out-of-band (e.g. a CLI reindex). Re-run index_project "
                        + "via MCP to align the async job state if you need it to match.",
                activeGeneration, "mcp-retrieval-facade",
                Map.of("activeGeneration", activeGeneration,
                        "lastRequestedJobGeneration", asyncGeneration == null ? "" : asyncGeneration,
                        "jobId", jobId == null ? "" : jobId));
    }

    private RetrievalStatus loadFailureStatus(AsyncIndexJobState state, RetrievalStatus loaded) {
        String asyncState = switch (loaded.freshness()) {
            case "NOT_INDEXED" -> "NOT_INDEXED";
            case "STALE" -> "FAILED";
            default -> "INCOMPATIBLE";
        };
        return RetrievalStatus.async(asyncState, state.projectRoot(), state.jobId(), loaded.artifactGenerationId(),
                loaded.graphGenerationId(), loaded.freshness(), state.requestedAt(), state.startedAt(),
                java.time.Instant.now(), null, state.timeInStateSeconds(), loaded.diagnostics(),
                loaded.validationSummary());
    }

    /**
     * Feature 248 (FR-006/FR-014, C8/C9/C10): the facade-local STALE_LOCK manifest-recovery mirror. Gives a
     * STALE_LOCK coordinator result the SAME manifest-derived recovery the NOT_INDEXED branch gets, so the
     * read is correct even when the facade's coordinator carries no {@link ManifestFreshnessProbe} (older
     * wiring). Returns:
     * <ul>
     *   <li>{@code null} when there is no FRESH on-disk manifest to recover from — the caller then falls
     *       through to the existing STALE/INCOMPATIBLE report (C9; absent → NOT_INDEXED, corrupt/incompatible
     *       → INCOMPATIBLE, neither is FRESH);
     *   <li>a {@link #loadFailureStatus} when the manifest is FRESH but the snapshot fails to load — the
     *       damaged-snapshot BACKSTOP (C10 / FR-014 / INV-7): the manifest fingerprint says FRESH but
     *       {@code loadStoredIndex} actually opens the generation and a load failure is NOT FRESH;
     *   <li>otherwise the FRESH manifest-derived status with one appended {@code index.stale_lock_recovered}
     *       WARN carrying the recovered (manifest) generation (C8).
     * </ul>
     * Read-only: it does NOT persist (the sticky persist is the coordinator's job, INV-4); when the
     * production probe is wired (FR-013) the coordinator recovers upstream and this branch is not reached.
     */
    private RetrievalStatus staleLockManifestRecovery(AsyncIndexJobState state, Path root) {
        var handle = new IndexWriterLock().tryAcquire(root);
        if (handle.isEmpty()) {
            return null;
        }
        try (var ignored = handle.get()) {
            return recoverStaleLockUnderWriterLock(state, root);
        }
    }

    private RetrievalStatus recoverStaleLockUnderWriterLock(AsyncIndexJobState state, Path root) {
        RetrievalStatus manifestStatus = manifestDerivedStatus(root);
        if (!"FRESH".equals(manifestStatus.freshness()) || !GenerationPublication.inspect(root).reusable()
                || !AsyncIndexingCoordinator.publicationAdvancedAfterJobStart(root, state)) {
            // No recoverable snapshot: absent manifest → NOT_INDEXED, corrupt/incompatible → INCOMPATIBLE.
            // Neither recovers STALE_LOCK; return null so the caller keeps the existing STALE report (C9).
            //
            // Feature 345 (final-review): deliberately NOT widened to loadedSuccessfully. This is not the
            // "did the load succeed" question the other three gates ask — it is "is there a snapshot worth
            // recovering a stale lock from", and answering it fail-closed only ever UNDER-claims. The
            // residual is recorded honestly: a STALE_LOCK over an INVALID generation reports STALE where
            // FR-035 would join to INVALID. It is unreachable on production wiring (with the real
            // ManifestFreshnessProbe the coordinator recovers STALE_LOCK to REUSED upstream and this
            // defensive mirror is never entered), so it is left rather than changed behind a fixture that
            // does not exist in production.
            return null;
        }
        // Damaged-snapshot backstop (FR-014 / INV-7): the manifest fingerprint trusts the snapshot, but the
        // facade actually loads it. A load failure on a manifest-FRESH-but-damaged generation is NOT FRESH.
        RetrievalService cachedService = boundServices().computeIfAbsent(root, runtimeFactory::create);
        RetrievalStatus loaded = cachedService.loadStoredIndex(root);
        if (!loadedSuccessfully(loaded)) {
            return loadFailureStatus(state, loaded);
        }
        List<Diagnostic> diagnostics = new java.util.ArrayList<>(manifestStatus.diagnostics());
        diagnostics.add(staleLockRecoveredDiagnostic(manifestStatus.artifactGenerationId()));
        return RetrievalStatus.async(manifestStatus.state(), manifestStatus.projectRoot(), manifestStatus.jobId(),
                manifestStatus.artifactGenerationId(), manifestStatus.graphGenerationId(),
                manifestStatus.freshness(), manifestStatus.requestedAt(), manifestStatus.startedAt(),
                manifestStatus.completedAt(), manifestStatus.queuePosition(),
                manifestStatus.timeInStateSeconds() == null ? 0L : manifestStatus.timeInStateSeconds(),
                diagnostics, manifestStatus.validationSummary());
    }

    private Diagnostic staleLockRecoveredDiagnostic(String manifestGeneration) {
        return new Diagnostic(IndexDiagnosticCodes.STALE_LOCK_RECOVERED, DiagnosticSeverity.WARN,
                "A previously recorded non-terminal indexing job was recovered from a complete on-disk index "
                        + "snapshot (generation " + manifestGeneration + "); the snapshot is served as FRESH.",
                List.of(), null, List.of(),
                "No action required; the recovered snapshot is served. Re-index with force to rebuild if the "
                        + "snapshot is stale.",
                manifestGeneration, "mcp-retrieval-facade");
    }

    private boolean hasStoredGeneration(AsyncIndexJobState state) {
        return state.artifactGenerationId() != null && state.graphGenerationId() != null;
    }

    private Diagnostic indexingInProgressDiagnostic() {
        return diagnostic("index.indexing_in_progress", DiagnosticSeverity.WARN,
                "Background indexing is running; this response uses the last completed bound generation when present.");
    }

    private Diagnostic diagnostic(String code, DiagnosticSeverity severity, String message) {
        return new Diagnostic(code, severity, message, List.of(), null, List.of(),
                "Call index_project with a projectRoot to bind or reuse a stored index.",
                "not-indexed", "mcp-retrieval-facade");
    }
}
