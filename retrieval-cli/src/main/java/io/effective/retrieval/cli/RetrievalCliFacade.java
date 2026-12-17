package io.effective.retrieval.cli;

import io.effective.retrieval.core.api.contract.RetrievalEnvelope;
import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.mcp.GetArtifactEnvelopes;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.FlowExplanationQuery;
import io.effective.retrieval.core.api.model.FlowExplanationResult;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.ResponseConfidenceCalculator;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.index.CoverageVerdictEvaluator;
import io.effective.retrieval.core.runtime.index.IndexWriterLock;
import io.effective.retrieval.core.runtime.index.ManifestStatusReader;
import io.effective.retrieval.core.runtime.index.ProjectRootGuard;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/**
 * Owns factory-created services; an injected service remains owned by its caller.
 * Callers must serialize operations and {@link #close()}. After close, service operations
 * throw {@link IllegalStateException}; registry metadata remains available.
 */
public class RetrievalCliFacade implements AutoCloseable {
    private final RetrievalService service;
    private final RetrievalRuntimeFactory runtimeFactory;
    private final Function<Path, RetrievalService> serviceCreator;
    private final IndexWriterLock writerLock = new IndexWriterLock();
    // Feature 107 (FR-008): the SHARED manifest-derived-status reader (same instance type the MCP facade
    // uses) so switch-project / status report identical fields across surfaces.
    private final ManifestStatusReader statusReader = new ManifestStatusReader();
    private RetrievalService activeService;
    // Feature 107: the active read root — set by switch-project (FR-008) or lazily by the first read
    // command (resolveReadRoot). status() derives the manifest-status from this root.
    private Path activeReadRoot;
    private boolean closed;

    public RetrievalCliFacade(RetrievalService service) {
        this(service, null);
    }

    private RetrievalCliFacade(
            RetrievalService service,
            RetrievalRuntimeFactory runtimeFactory
    ) {
        this(service, runtimeFactory, runtimeFactory == null ? null : runtimeFactory::create);
    }

    RetrievalCliFacade(RetrievalService service, RetrievalRuntimeFactory runtimeFactory,
                       Function<Path, RetrievalService> serviceCreator) {
        this.service = Objects.requireNonNull(service, "service");
        this.runtimeFactory = runtimeFactory;
        this.serviceCreator = runtimeFactory == null ? null : Objects.requireNonNull(serviceCreator, "serviceCreator");
    }

    private RetrievalService createService(Path root) {
        ensureOpen();
        return serviceCreator.apply(root);
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("CLI facade is closed");
        }
    }

    /** Detaches the active binding and releases only services created by this facade. */
    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        RetrievalService owned = activeService;
        activeService = null;
        activeReadRoot = null;
        releaseOwned(owned);
    }

    private static void releaseOwned(RetrievalService owned) {
        if (owned != null) {
            try {
                owned.release();
            } catch (RuntimeException ignored) {
                // Cleanup must not replace the operation's result or primary failure.
            }
        }
    }

    private void publishActive(RetrievalService candidate, Path root) {
        RetrievalService previous = activeService;
        activeService = candidate;
        activeReadRoot = root;
        if (previous != candidate) {
            releaseOwned(previous);
        }
    }

    /**
     * Feature 339 — the edge-type registry, for folding the negative-claim posture of a query's type
     * scope in the shared response renderers. Null without a runtime factory (posture key omitted).
     */
    public io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry edgeTypeRegistry() {
        return runtimeFactory == null ? null : runtimeFactory.edgeTypeRegistry();
    }

    RetrievalRuntimeFactory agentFactory() {
        return Objects.requireNonNull(runtimeFactory, "Agent commands require a local runtime");
    }

    public static RetrievalCliFacade withRuntimeFactory(RetrievalRuntimeFactory runtimeFactory) {
        return new RetrievalCliFacade(new RetrievalService(),
                Objects.requireNonNull(runtimeFactory, "runtimeFactory"));
    }

    public RetrievalStatus index(Path projectRoot) {
        return index(projectRoot, false);
    }

    /**
     * Feature 174 (Fix 1): the {@code index} entry point with an explicit {@code force} flag. When
     * {@code force} is true, runs a forced full rebuild ({@link RetrievalService#indexProjectForced}) —
     * the operator-facing recovery path the INCOMPATIBLE remediation text names ({@code --force}). This
     * bypasses the incremental/NOOP fast paths and discards the fact cache, so a Lucene-only
     * incompatibility (valid cache header, stale Lucene) cannot reproduce stale facts (SC-003). When
     * {@code force} is false the behavior is byte-identical to the historic no-flag re-index.
     */
    public RetrievalStatus index(Path projectRoot, boolean force) {
        ensureOpen();
        Path root = projectRoot.toAbsolutePath().normalize();
        // Feature 194 (FR-001..005): the project-root create-guard runs BEFORE writerLock.tryAcquire —
        // the verified earliest creation point on this path (tryAcquire creates
        // <root>/.effective-retrieval/) — so a refused request creates NOTHING on disk.
        ProjectRootGuard.Verdict verdict = ProjectRootGuard.evaluate(root, force);
        if (verdict instanceof ProjectRootGuard.Refusal refusal) {
            return new RetrievalStatus(null, null, "FAILED", List.of(refusal.diagnostic()));
        }
        List<io.effective.retrieval.core.api.model.Diagnostic> guardWarnings =
                ((ProjectRootGuard.Proceed) verdict).warnings();
        java.util.Optional<IndexWriterLock.LockHandle> handle = writerLock.tryAcquire(root);
        if (handle.isEmpty()) {
            return new RetrievalStatus(null, null, "FAILED",
                    List.of(diagnostic("index.duplicate_writer", DiagnosticSeverity.ERROR,
                            "Another CLI or MCP process is already indexing this project.")));
        }
        try (IndexWriterLock.LockHandle owner = handle.get()) {
            RetrievalStatus status;
            if (runtimeFactory != null) {
                publishActive(createService(root), root);
                status = activeService.indexProjectOwned(root, force, owner);
            } else if (service.coordinator() != null) {
                status = service.indexProjectOwned(root, force, owner);
            } else {
                status = force ? service.indexProjectForced(root) : service.indexProject(root);
            }
            return withGuardWarnings(status, guardWarnings);
        }
    }

    /**
     * Feature 194 (FR-007/FR-009, D4): prepends the guard's run-premise WARNs (rule order) onto the
     * run-status diagnostics. NOT persisted into the manifest — a later {@code status} call does not
     * replay them. The zero-warning path returns the status object unchanged (byte-identity for normal
     * marker-rich roots, FR-010).
     */
    static RetrievalStatus withGuardWarnings(RetrievalStatus status,
            List<io.effective.retrieval.core.api.model.Diagnostic> guardWarnings) {
        if (guardWarnings.isEmpty()) {
            return status;
        }
        java.util.List<io.effective.retrieval.core.api.model.Diagnostic> merged =
                new java.util.ArrayList<>(guardWarnings);
        merged.addAll(status.diagnostics());
        // Feature 345: this REBUILDS the record component by component, so a component omitted here is
        // silently dropped — the 332-class defect. completeness and censusSummary must ride through.
        return new RetrievalStatus(status.artifactGenerationId(), status.graphGenerationId(),
                status.freshness(), merged, status.state(), status.projectRoot(), status.jobId(),
                status.requestedAt(), status.startedAt(), status.completedAt(), status.queuePosition(),
                status.timeInStateSeconds(), status.validationSummary(), status.completeness(),
                status.censusSummary());
    }

    public RetrievalStatus status() {
        // Feature 107 (FR-005/SC-002): derive status from the active on-disk manifest via the SHARED
        // ManifestStatusReader, so the CLI `status` and the MCP `index_status` report identical
        // generation/freshness/diagnostics/validation-summary for the same on-disk manifest (MCP/CLI parity).
        // Falls back to the plain service status when no runtime factory / manifest resolves (e.g. an
        // un-wired embedded service in contract fixtures).
        if (runtimeFactory == null) {
            return currentService().status();
        }
        currentService(); // ensure the active service is loaded for subsequent reads (search/get/trace)
        Path root = activeReadRoot != null ? activeReadRoot : resolveReadRoot();
        return statusReader.manifestDerived(root, null, null)
                .orElseGet(() -> statusReader.notIndexed("No indexed project resolved at " + root + "."));
    }

    /**
     * Feature 107 US3 (FR-008): binds the active service to {@code projectRoot} and returns the
     * manifest-derived status — the SAME shared {@link ManifestStatusReader} logic the MCP
     * {@code switch_project} tool uses (MCP/CLI parity, constitution V). On a root with no READABLE
     * on-disk index the prior active binding is preserved and a bounded {@code NOT_INDEXED} status carrying
     * {@code index.switch_failed} is returned; never throws.
     *
     * <p>Feature 345 (final-review C1): "readable" is
     * {@link CoverageVerdictEvaluator#loadedSuccessfully(String)}, NOT {@code "FRESH"} — the same shared
     * predicate the MCP facade's bind gates use. Gating on {@code FRESH} made every {@code INVALID}
     * generation unbindable and therefore invisible to every read command.
     *
     * <p><b>Round 2 correction.</b> The round-1 note here said sharing the predicate meant the two
     * surfaces "cannot drift". They did: the MCP facade has a SECOND bind route
     * ({@code McpRetrievalFacade.ensureAutoBound}, the default-tier one) which kept a private
     * {@code FRESH}-only gate, so an {@code INVALID} generation stayed bindable from the CLI and
     * unreachable over MCP. A shared predicate prevents drift only where every gate calls it —
     * {@code InvalidFreshnessConsumerInventoryTest} is what enumerates the gates, and SC-008 is what the
     * cross-surface cells assert; neither is implied by this one call site.
     */
    public RetrievalStatus switchProject(Path projectRoot) {
        ensureOpen();
        Objects.requireNonNull(projectRoot, "projectRoot");
        Path root = projectRoot.toAbsolutePath().normalize();
        if (runtimeFactory == null) {
            return statusReader.switchFailed(root);
        }
        RetrievalService candidate = null;
        try {
            candidate = createService(root);
            RetrievalStatus loaded = candidate.loadStoredIndex(root);
            if (!CoverageVerdictEvaluator.loadedSuccessfully(loaded.freshness())
                    && !io.effective.retrieval.core.runtime.index.GenerationPublication.readableSurvivors(loaded)) {
                // Preserve the prior active binding (a failed switch never unbinds a working project).
                return statusReader.switchFailed(root);
            }
            publishActive(candidate, root);
        } catch (RuntimeException ex) {
            return statusReader.switchFailed(root);
        } finally {
            if (candidate != activeService) {
                releaseOwned(candidate);
            }
        }
        // CLI has no async coordinator → null async generation/jobId (no mismatch WARN on the CLI surface).
        return statusReader.manifestDerived(root, null, null)
                .orElseGet(() -> statusReader.switchFailed(root));
    }

    public List<RankedResult> search(
            String query,
            String kindFilter,
            String moduleFilter,
            RetrievalControls controls
    ) {
        return currentService().searchArtifacts(query, kindFilter, moduleFilter, controls);
    }

    public AgentNavigationResponse<RankedResult> searchForAgent(
            String query,
            String kindFilter,
            String moduleFilter,
            RetrievalControls controls
    ) {
        return currentService().searchArtifactsForAgent(query, kindFilter, moduleFilter, controls);
    }

    public AgentNavigationResponse<RankedResult> searchForAgent(
            String query,
            String kindFilter,
            String moduleFilter,
            RetrievalControls controls,
            String cursor
    ) {
        return searchForAgent(query, kindFilter, moduleFilter, controls, cursor, false);
    }

    /** Feature 091a (C3): carries the boundary-detected invalid-testScope flag to the shared service. */
    public AgentNavigationResponse<RankedResult> searchForAgent(
            String query,
            String kindFilter,
            String moduleFilter,
            RetrievalControls controls,
            String cursor,
            boolean invalidTestScope
    ) {
        return currentService().searchArtifactsForAgent(query, kindFilter, moduleFilter, controls, cursor,
                invalidTestScope);
    }

    /**
     * Feature 289: carries the boundary-detected invalid-minConfidence/invalid-phase flags (in addition
     * to invalidTestScope) to the shared service, mirroring the same fall-back-not-fail precedent.
     */
    public AgentNavigationResponse<RankedResult> searchForAgent(
            String query,
            String kindFilter,
            String moduleFilter,
            RetrievalControls controls,
            String cursor,
            boolean invalidTestScope,
            boolean invalidMinConfidence,
            boolean invalidPhase
    ) {
        return currentService().searchArtifactsForAgent(query, kindFilter, moduleFilter, controls, cursor,
                invalidTestScope, invalidMinConfidence, invalidPhase);
    }

    public RetrievalEnvelope<Artifact> get(String artifactId) {
        RetrievalService current = currentService();
        return current.readVerified(() -> {
            RetrievalStatus status = current.status();
            return GetArtifactEnvelopes.build(artifactId, current.getArtifact(artifactId), status, false, List.of());
        });
    }

    public io.effective.retrieval.core.api.model.structure.ArtifactStructure describeStructure(
            io.effective.retrieval.core.runtime.structure.StructureRequest request) {
        return currentService().describeStructure(request);
    }

    public io.effective.retrieval.core.api.model.cluster.ClusterPacket clusterForArtifact(
            io.effective.retrieval.core.runtime.cluster.ClusterForArtifactRequest request) {
        return currentService().clusterForArtifact(request);
    }

    public io.effective.retrieval.core.api.model.cluster.ClusterPacket describeCluster(
            io.effective.retrieval.core.runtime.cluster.DescribeClusterRequest request) {
        return currentService().describeCluster(request);
    }

    public io.effective.retrieval.core.api.model.cluster.ClusterPacket listClusters(
            io.effective.retrieval.core.runtime.cluster.ListClustersRequest request) {
        return currentService().listClusters(request);
    }

    /**
     * Feature 111: the bounded {@code architecture} overview for the active read root (resolved like every
     * other CLI read command). Delegates to the shared architecture-overview service via the loaded
     * {@link RetrievalService}. Unbound/unindexed → {@code architecture.not_indexed} (never throws).
     */
    public io.effective.retrieval.core.runtime.architecture.ArchitectureOverview getArchitecture() {
        return currentService().getArchitecture();
    }

    /**
     * Feature 111: the overview for an EXPLICIT project root (the optional {@code --project-root} flag).
     * Resolves/loads that root's service and delegates. A missing/unreadable index returns the not-indexed
     * envelope.
     */
    public io.effective.retrieval.core.runtime.architecture.ArchitectureOverview getArchitecture(
            Path projectRoot) {
        if (projectRoot == null) {
            return getArchitecture();
        }
        return withProjectService(projectRoot, RetrievalService::getArchitecture);
    }

    /**
     * Feature 113: the bounded {@code test-coverage} view for {@code subjectId} against the active read root.
     * Delegates to the shared coverage service via the loaded {@link RetrievalService} — the SAME path the
     * MCP {@code get_test_coverage} tool uses. Unbound/unindexed/unknown subject →
     * {@code test_coverage.not_indexed} (never throws).
     */
    public io.effective.retrieval.core.runtime.coverage.TestCoverageView getTestCoverage(String subjectId) {
        return currentService().getTestCoverage(subjectId);
    }

    public io.effective.retrieval.core.runtime.coverage.TestCoverageView coveragePage(
            String subject, Path root, io.effective.retrieval.core.runtime.coverage.CoveragePageRequest request) {
        if (root == null) return currentService().getTestCoveragePage(subject, request).view();
        return withProjectService(root, service -> service.getTestCoveragePage(subject, request.atRoot(root)).view());
    }

    /**
     * Feature 113: the coverage view for an EXPLICIT project root (the optional {@code --project-root} flag).
     * Resolves/loads that root's service and delegates. A missing/unreadable index returns the not-indexed
     * envelope.
     */
    public io.effective.retrieval.core.runtime.coverage.TestCoverageView getTestCoverage(
            String subjectId, Path projectRoot) {
        if (projectRoot == null) {
            return getTestCoverage(subjectId);
        }
        return withProjectService(projectRoot, loaded -> loaded.getTestCoverage(subjectId));
    }

    /**
     * Feature 086: the bounded {@code fix-context} packet for {@code subjectId} against the active read root.
     * Delegates to the shared fix-context service via the loaded {@link RetrievalService} — the SAME path the
     * MCP {@code assemble_fix_context} tool uses. Unbound/unindexed/unknown subject →
     * {@code fix_context.not_indexed}; non-java.method → {@code fix_context.unsupported_subject_kind} (never
     * throws).
     */
    public io.effective.retrieval.core.runtime.fixcontext.FixContextPacket assembleFixContext(String subjectId) {
        return currentService().assembleFixContext(subjectId);
    }

    /** Feature 181: the standalone {@code risk} block for {@code subjectId} against the active read root. */
    public io.effective.retrieval.core.runtime.fixcontext.risk.RiskBlock risk(String subjectId) {
        return currentService().risk(subjectId);
    }

    /** Feature 181: the {@code risk} block for an EXPLICIT project root (the {@code --project-root} flag). */
    public io.effective.retrieval.core.runtime.fixcontext.risk.RiskBlock risk(String subjectId, Path projectRoot) {
        if (projectRoot == null) {
            return risk(subjectId);
        }
        return withProjectService(projectRoot, loaded -> loaded.risk(subjectId));
    }

    /** Feature 180: the deterministic {@code assemble_related_context} packet (shared service path). */
    public io.effective.retrieval.core.runtime.context.RelatedContextResponse assembleRelatedContext(
            io.effective.retrieval.core.runtime.context.RelatedContextRequest request) {
        return currentService().assembleRelatedContext(request);
    }

    /** Feature 180: the related-context packet for an EXPLICIT project root (the {@code --project-root} flag). */
    public io.effective.retrieval.core.runtime.context.RelatedContextResponse assembleRelatedContext(
            io.effective.retrieval.core.runtime.context.RelatedContextRequest request, Path projectRoot) {
        if (projectRoot == null) {
            return assembleRelatedContext(request);
        }
        return withProjectService(projectRoot, loaded -> loaded.assembleRelatedContext(request));
    }

    /**
     * Feature 086: the fix-context packet for an EXPLICIT project root (the optional {@code --project-root}
     * flag). Resolves/loads that root's service and delegates. A missing/unreadable index returns the
     * not-indexed envelope.
     */
    public io.effective.retrieval.core.runtime.fixcontext.FixContextPacket assembleFixContext(
            String subjectId, Path projectRoot) {
        if (projectRoot == null) {
            return assembleFixContext(subjectId);
        }
        return withProjectService(projectRoot, loaded -> loaded.assembleFixContext(subjectId));
    }

    /**
     * Feature 212 (RC1a): the {@code review-context} packet against the active read root (the SAME shared
     * service path the MCP {@code assemble_review_context} tool uses — MCP/CLI parity).
     */
    public io.effective.retrieval.core.api.model.review.ReviewPacket assembleReviewContext(
            String role,
            java.util.List<io.effective.retrieval.core.api.model.review.ReviewTarget> targets,
            java.util.List<io.effective.retrieval.core.api.model.review.ReviewFragment> fragments,
            io.effective.retrieval.core.api.model.review.ReviewControls controls,
            io.effective.retrieval.core.api.model.review.ReviewExecution execution,
            String cursor) {
        return currentService().assembleReviewContext(role, targets, fragments, controls, execution, cursor);
    }

    /** Feature 212 (RC1a): the review-context packet for an EXPLICIT project root (--project-root). */
    public io.effective.retrieval.core.api.model.review.ReviewPacket assembleReviewContext(
            String role,
            java.util.List<io.effective.retrieval.core.api.model.review.ReviewTarget> targets,
            java.util.List<io.effective.retrieval.core.api.model.review.ReviewFragment> fragments,
            io.effective.retrieval.core.api.model.review.ReviewControls controls,
            io.effective.retrieval.core.api.model.review.ReviewExecution execution,
            String cursor, Path projectRoot) {
        if (projectRoot == null) {
            return assembleReviewContext(role, targets, fragments, controls, execution, cursor);
        }
        return withProjectService(projectRoot, loaded -> loaded.assembleReviewContext(
                role, targets, fragments, controls, execution, cursor));
    }

    /**
     * Feature 168: the EVOLVED {@code fix-context} packet with an optional {@code tokenBudget} (BYTES guarantee)
     * + {@code intent} (Tier-2+ re-weighting) against the active read root. Same shared service path.
     */
    public io.effective.retrieval.core.runtime.fixcontext.FixContextPacket assembleFixContext(
            String subjectId, Integer tokenBudget,
            io.effective.retrieval.core.runtime.fixcontext.Intent intent) {
        return currentService().assembleFixContext(subjectId, tokenBudget, intent);
    }

    /** Feature 168: the EVOLVED packet for an EXPLICIT project root (budget/intent). */
    public io.effective.retrieval.core.runtime.fixcontext.FixContextPacket assembleFixContext(
            String subjectId, Integer tokenBudget,
            io.effective.retrieval.core.runtime.fixcontext.Intent intent, Path projectRoot) {
        if (projectRoot == null) {
            return assembleFixContext(subjectId, tokenBudget, intent);
        }
        return withProjectService(projectRoot, loaded -> loaded.assembleFixContext(subjectId, tokenBudget, intent));
    }

    /**
     * Feature 151: the bounded {@code validate-refactoring} result for {@code subjectId} + {@code changeType}
     * against the active read root. Delegates to the shared validate-refactoring service via the loaded
     * {@link RetrievalService} — the SAME path the MCP {@code validate_refactoring} tool uses (constitution V).
     * Error paths return the pinned envelopes and are NEVER SAFE (never throws).
     */
    public io.effective.retrieval.core.runtime.validate.ValidationResult validateRefactoring(
            String subjectId, String changeType, String newName, String newSignature, String newPath,
            boolean includeInferred) {
        return currentService().validateRefactoring(subjectId, changeType, newName, newSignature, newPath,
                includeInferred);
    }

    /**
     * Feature 151: the validate-refactoring result for an EXPLICIT project root (the optional
     * {@code --project-root} flag). Resolves/loads that root's service and delegates.
     */
    public io.effective.retrieval.core.runtime.validate.ValidationResult validateRefactoring(
            String subjectId, String changeType, String newName, String newSignature, String newPath,
            boolean includeInferred, Path projectRoot) {
        if (projectRoot == null) {
            return validateRefactoring(subjectId, changeType, newName, newSignature, newPath, includeInferred);
        }
        return withProjectService(projectRoot, loaded -> loaded.validateRefactoring(
                subjectId, changeType, newName, newSignature, newPath, includeInferred));
    }

    /**
     * Feature 152: the bounded {@code recommend-tests} result for {@code artifactIds} against the active read
     * root. Delegates to the shared recommend-tests service via the loaded {@link RetrievalService} — the SAME
     * path the MCP {@code recommend_tests} tool uses (constitution V). Never throws.
     */
    public io.effective.retrieval.core.runtime.recommendtests.RecommendTestsResult recommendTests(
            java.util.List<String> artifactIds, boolean includeExtended, int maxTestsPerTier) {
        return currentService().recommendTests(artifactIds, includeExtended, maxTestsPerTier);
    }

    /**
     * Feature 191: the bounded {@code find-unreferenced} negative-search page against the active read
     * root. Delegates to the shared find-unreferenced service via the loaded {@link RetrievalService} —
     * the SAME path the MCP {@code find_unreferenced} tool uses (constitution V). Never throws.
     */
    public io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedResult findUnreferenced(
            io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedRequest request) {
        return currentService().findUnreferenced(request);
    }

    /**
     * Feature 236: the bounded {@code smells} result against the active read root. Delegates to the shared
     * {@link RetrievalService#detectSmells} — the SAME path the MCP {@code detect_smells} tool uses
     * (constitution rule 5). Never throws.
     */
    /**
     * Feature 321: {@link io.effective.retrieval.core.runtime.service.RetrievalService#checkFacts} —
     * the SAME path the MCP {@code check_facts} tool uses (constitution rule 5).
     */
    public io.effective.retrieval.core.api.model.claims.ClaimBatchResult checkFacts(
            java.util.List<io.effective.retrieval.core.api.model.claims.FactClaim> claims) {
        return currentService().checkFacts(claims);
    }

    public io.effective.retrieval.core.api.model.smell.DetectSmellsResult detectSmells(
            io.effective.retrieval.core.runtime.smells.DetectSmellsRequest request) {
        return currentService().detectSmells(request);
    }

    /**
     * Feature 193: the bounded {@code explain-stack-trace} result against the active read root.
     * Delegates to the shared stack-trace explain service via the loaded {@link RetrievalService} —
     * the SAME path the MCP {@code explain_stack_trace} tool uses (constitution V). The explicit
     * {@code rawSizeBytes} lets the {@code --file} path read only the capped prefix from disk while
     * reporting the true file size honestly. Never throws.
     */
    public io.effective.retrieval.core.runtime.stacktrace.StackTraceExplainResult explainStackTrace(
            String stackTrace, long rawSizeBytes) {
        return currentService().explainStackTrace(stackTrace, rawSizeBytes);
    }

    /**
     * Feature 152: the recommend-tests result for an EXPLICIT project root (the optional {@code --project-root}
     * flag). Resolves/loads that root's service and delegates.
     */
    public io.effective.retrieval.core.runtime.recommendtests.RecommendTestsResult recommendTests(
            java.util.List<String> artifactIds, boolean includeExtended, int maxTestsPerTier, Path projectRoot) {
        if (projectRoot == null) {
            return recommendTests(artifactIds, includeExtended, maxTestsPerTier);
        }
        return withProjectService(projectRoot, loaded -> loaded.recommendTests(artifactIds, includeExtended, maxTestsPerTier));
    }

    /**
     * Feature 149: the bounded {@code get-fragment} entry point for the CLI surface. Delegates to the
     * shared {@link RetrievalService#getCodeFragment} — the SAME path the MCP {@code get_code_fragment}
     * tool uses (constitution V). READ-ONLY: no indexing. Never throws; on error the returned
     * {@link io.effective.retrieval.core.runtime.source.FragmentResult} has {@code content==null}.
     *
     * @param projectRoot   explicit project root (null = resolve via active read root)
     * @param artifactId    the artifact ID to fetch a fragment for
     * @param evidenceIndex 0-based evidence index (null = primary = 0)
     * @param contextLines  extra context lines around the range (clamped: negative→0, >10→10)
     */
    public io.effective.retrieval.core.runtime.source.FragmentResult getCodeFragment(
            Path projectRoot,
            String artifactId,
            Integer evidenceIndex,
            int contextLines
    ) {
        ensureOpen();
        Path effectiveRoot = projectRoot != null
                ? projectRoot.toAbsolutePath().normalize()
                : currentReadRoot();
        return currentService().getCodeFragment(effectiveRoot, artifactId, evidenceIndex, contextLines,
                io.effective.retrieval.mcp.tools.GetCodeFragmentTool.MAX_RESPONSE_SIZE);
    }

    /**
     * Returns the current read root for non-index read commands. Mirrors the internal lazy resolution
     * used by the existing read commands; returns a CWD-derived fallback when nothing is bound.
     */
    private Path currentReadRoot() {
        ensureOpen();
        if (activeReadRoot != null) {
            return activeReadRoot;
        }
        try {
            activeReadRoot = resolveReadRoot();
            return activeReadRoot;
        } catch (RuntimeException ex) {
            return java.nio.file.Paths.get(System.getProperty("user.dir")).toAbsolutePath().normalize();
        }
    }

    /**
     * Feature 533 (US3, contracts/receipts.md): the skip receipts of the project {@code index status} resolves, answered
     * by the same {@code SkipReceiptQuery} as {@code manage_project_index action=receipts}.
     */
    public Map<String, Object> receipts(io.effective.retrieval.core.runtime.index.receipts.SkipReceiptQuery.Request request) {
        return io.effective.retrieval.core.runtime.index.receipts.SkipReceiptQuery.run(currentReadRoot(), request);
    }

    /**
     * Feature 094 (T033, D-4): exports the current project's workspace into a bundle at the given path.
     * Delegates to the shared {@link RetrievalService} — same path as the MCP {@code export_snapshot} tool
     * (constitution V). Returns a bounded {@link RetrievalStatus} (never throws).
     */
    public RetrievalStatus exportSnapshot(Path bundleTarget) {
        Objects.requireNonNull(bundleTarget, "bundleTarget");
        return currentService().exportSnapshot(bundleTarget);
    }

    /**
     * Feature 094 (T033, D-4): imports a bundle from the given path into the current project's workspace.
     * Delegates to the shared {@link RetrievalService} — same path as the MCP {@code import_snapshot} tool
     * (constitution V). Returns a bounded {@link RetrievalStatus} (never throws).
     */
    public RetrievalStatus importSnapshot(Path bundleSource, boolean overwrite) {
        Objects.requireNonNull(bundleSource, "bundleSource");
        return currentService().importSnapshot(bundleSource, overwrite);
    }

    public RetrievalService.TraverseResult traverse(RetrievalService.TraverseQuery query) {
        return currentService().traverse(query);
    }

    public RetrievalService.TracePathResult trace(String fromArtifactId, String toArtifactId) {
        return currentService().tracePath(fromArtifactId, toArtifactId);
    }

    public ImpactResult impact(ImpactQuery query) {
        return currentService().impact(query);
    }

    /**
     * Feature 272 (T048, US3) — the {@code structural-search} delegate. Routes through the SAME bound
     * {@code RetrievalService.structuralSearchOutcome(...)} path the MCP facade uses, so the CLI verb and
     * the MCP {@code structural_search} tool share one validate -> compile -> rank -> disclose -> paginate
     * service and stay byte-identical under {@code --format json} (FR-001/SC-005).
     */
    public io.effective.retrieval.core.api.model.structural.StructuralSearchOutcome structuralSearch(
            io.effective.retrieval.core.api.model.structural.StructuralSearchRequest request) {
        return currentService().structuralSearchOutcome(request);
    }

    /** Feature 292 — the {@code resolve} delegate; same service path as MCP {@code resolve_symbol}. */
    public io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolOutcome resolveSymbol(
            io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolRequest request) {
        return currentService().resolveSymbol(request);
    }

    public FlowExplanationResult explainFlow(FlowExplanationQuery query) {
        return currentService().explainFlow(query);
    }

    /**
     * Feature 182 — the any→any proof-trace path, shared with the MCP {@code explain_related} tool
     * (FR-015/SC-005). Routes through the same {@link io.effective.retrieval.core.runtime.explain
     * .ExplainRelatedFormatter} over the bound service + the 178 registry so MCP and CLI JSON are
     * byte-identical.
     */
    public io.effective.retrieval.core.runtime.explain.ProofTrace explainRelated(
            io.effective.retrieval.core.runtime.explain.ExplainRelatedRequest request) {
        io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry registry =
                runtimeFactory == null ? null : runtimeFactory.edgeTypeRegistry();
        return new io.effective.retrieval.core.runtime.explain.ExplainRelatedFormatter(currentService(), registry)
                .formatTargetMode(request);
    }

    /** Feature 169 — shares the RetrievalService trace path with the MCP tools (FR-015/SC-005). */
    public io.effective.retrieval.core.runtime.trace.EntrypointTraceResult traceFromEntrypoint(
            String entrypoint, String method,
            io.effective.retrieval.core.api.model.RetrievalControls controls, String cursor) {
        return currentService().traceFromEntrypoint(entrypoint, method, controls, cursor);
    }

    /** Feature 169 — shares the RetrievalService trace path with the MCP tools (FR-015/SC-005). */
    public io.effective.retrieval.core.runtime.trace.TableTraceResult traceFromTable(
            String tableName, io.effective.retrieval.core.api.model.RetrievalControls controls, String cursor) {
        return currentService().traceFromTable(tableName, controls, cursor);
    }

    private <T> T withProjectService(Path projectRoot, Function<RetrievalService, T> operation) {
        if (runtimeFactory == null) {
            return operation.apply(currentService());
        }
        Path root = projectRoot.toAbsolutePath().normalize();
        RetrievalService temporary = createService(root);
        try {
            temporary.loadStoredIndex(root);
            return operation.apply(temporary);
        } finally {
            releaseOwned(temporary);
        }
    }

    private RetrievalService currentService() {
        ensureOpen();
        if (activeService != null) {
            return activeService;
        }
        if (runtimeFactory != null) {
            // CLI read commands run in their own JVM (one command per process), so the
            // in-memory index from a prior `index` call is not available. Lazily wire a
            // service bound to the project root and load the persisted index from
            // <root>/.effective-retrieval so status/search/get/trace/... work standalone.
            // Root resolution: EFFECTIVE_RETRIEVAL_ROOT env override, else the working
            // directory. loadStoredIndex is a no-op (NOT_INDEXED) when no manifest exists,
            // so this is safe when the project has not been indexed yet.
            Path root = resolveReadRoot();
            RetrievalService loaded = createService(root);
            try {
                loaded.loadStoredIndex(root);
                publishActive(loaded, root);
                return activeService;
            } finally {
                if (loaded != activeService) {
                    releaseOwned(loaded);
                }
            }
        }
        return service;
    }

    private static Path resolveReadRoot() {
        String override = System.getenv("EFFECTIVE_RETRIEVAL_ROOT");
        Path root = (override == null || override.isBlank())
                ? Path.of(System.getProperty("user.dir"))
                : Path.of(override);
        return root.toAbsolutePath().normalize();
    }

    private Diagnostic diagnostic(String code, DiagnosticSeverity severity, String message) {
        return new Diagnostic(code, severity, message, List.of(), null, List.of(),
                "Wait for the active index operation to finish, then retry CLI index.",
                "not-indexed", "retrieval-cli");
    }
}
