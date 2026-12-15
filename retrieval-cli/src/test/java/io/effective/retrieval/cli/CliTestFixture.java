package io.effective.retrieval.cli;

import io.effective.retrieval.core.api.contract.RetrievalEnvelope;
import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.mcp.GetArtifactEnvelopes;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.FlowExplanationQuery;
import io.effective.retrieval.core.api.model.FlowExplanationResult;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.ResponseConfidenceCalculator;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.api.model.cluster.ClusterPacket;
import io.effective.retrieval.core.api.model.structure.ArtifactIdentity;
import io.effective.retrieval.core.api.model.structure.ArtifactStructure;
import io.effective.retrieval.core.runtime.architecture.ArchitectureOverview;
import io.effective.retrieval.core.runtime.cluster.ClusterForArtifactRequest;
import io.effective.retrieval.core.runtime.cluster.DescribeClusterRequest;
import io.effective.retrieval.core.runtime.cluster.ListClustersRequest;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.source.FragmentResult;
import io.effective.retrieval.core.runtime.structure.StructureRequest;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * 126: shared CLI test fixture for all strict-JSON output tests. Provides a deterministic stub
 * {@link RetrievalCliFacade} and a helper to invoke {@link JavaRetrievalCli#execute} with separate
 * stdout/stderr captures.
 *
 * <p>Documented IDs available in assertions:
 * <ul>
 *   <li>{@link #KNOWN_ARTIFACT_ID} — a java.class artifact for get/describe-structure/fix-context/
 *       test-coverage/impact/explain</li>
 *   <li>{@link #KNOWN_SOURCE_ID} / {@link #KNOWN_TARGET_ID} — from/to IDs for trace/traverse</li>
 *   <li>Clustering is NOT enabled in this fixture; cluster commands return empty packets
 *       (documented path: empty/none-found, valid JSON).</li>
 * </ul>
 */
public final class CliTestFixture {

    /** A deterministic artifact ID present in the stub fixture for get/structure/coverage/fix-context. */
    public static final String KNOWN_ARTIFACT_ID = "java.class:com.example.OrderService";

    /** From-artifact for trace/traverse. */
    public static final String KNOWN_SOURCE_ID = "java.class:com.example.OrderService";

    /** To-artifact for trace/traverse. */
    public static final String KNOWN_TARGET_ID = "java.class:com.example.PaymentService";

    /** An artifact ID that does NOT exist in the fixture (for operational-failure tests). */
    public static final String UNKNOWN_ARTIFACT_ID = "java.class:com.example.DoesNotExist";

    private CliTestFixture() {
    }

    /**
     * Returns a new {@link StubFacade} with deterministic canned responses for every public command.
     */
    public static StubFacade facade() {
        return new StubFacade();
    }

    /**
     * Invokes {@code JavaRetrievalCli.execute} with separately captured stdout/stderr.
     *
     * @return an {@link Invocation} with the exit code and captured stream contents
     */
    public static Invocation run(RetrievalCliFacade facade, String... args) {
        ByteArrayOutputStream stdoutBuf = new ByteArrayOutputStream();
        ByteArrayOutputStream stderrBuf = new ByteArrayOutputStream();
        PrintStream stdout = new PrintStream(stdoutBuf, true, StandardCharsets.UTF_8);
        PrintStream stderr = new PrintStream(stderrBuf, true, StandardCharsets.UTF_8);
        int exitCode = JavaRetrievalCli.execute(args, facade, stdout, stderr);
        stdout.flush();
        stderr.flush();
        return new Invocation(
                exitCode,
                stdoutBuf.toString(StandardCharsets.UTF_8),
                stderrBuf.toString(StandardCharsets.UTF_8));
    }

    /** Captures a single CLI invocation. */
    public record Invocation(int exitCode, String stdout, String stderr) {
    }

    /**
     * Stub facade returning deterministic, non-empty canned data for every public command.
     * Clustering is disabled (returns empty packets). All methods return valid data without
     * touching the filesystem or a real index.
     */
    public static class StubFacade extends RetrievalCliFacade {

        public StubFacade() {
            super(new RetrievalService());
        }

        // Feature 174 (Fix 1): the CLI index command routes through index(Path, boolean force); override it
        // (not the 1-arg form) so the stub stays filesystem-free for both the plain and --force routes.
        @Override
        public RetrievalStatus index(Path projectRoot, boolean force) {
            return new RetrievalStatus("gen-artifacts-1", "gen-graph-1", "FRESH", List.of());
        }

        @Override
        public RetrievalStatus status() {
            return new RetrievalStatus("gen-artifacts-1", "gen-graph-1", "FRESH", List.of());
        }

        @Override
        public RetrievalStatus switchProject(Path projectRoot) {
            return new RetrievalStatus("gen-artifacts-1", "gen-graph-1", "FRESH", List.of());
        }

        @Override
        public AgentNavigationResponse<RankedResult> searchForAgent(
                String query, String kindFilter, String moduleFilter, RetrievalControls controls) {
            return stubSearchResponse();
        }

        @Override
        public AgentNavigationResponse<RankedResult> searchForAgent(
                String query, String kindFilter, String moduleFilter,
                RetrievalControls controls, String cursor) {
            return stubSearchResponse();
        }

        @Override
        public AgentNavigationResponse<RankedResult> searchForAgent(
                String query, String kindFilter, String moduleFilter,
                RetrievalControls controls, String cursor, boolean invalidTestScope) {
            return stubSearchResponse();
        }

        @Override
        public RetrievalEnvelope<Artifact> get(String artifactId) {
            // Feature 129: go through the shared helper so the stub exercises the real error contract.
            // Status has a live generation (non-null artifactGenerationId) so unknown IDs hit the
            // artifact.not_found branch (not the not-indexed branch). No artifacts in the stub → empty.
            RetrievalStatus stubStatus = new RetrievalStatus("gen-artifacts-1", "gen-graph-1", "FRESH", List.of());
            return GetArtifactEnvelopes.build(artifactId, java.util.Optional.empty(), stubStatus, false, List.of());
        }

        @Override
        public ArtifactStructure describeStructure(StructureRequest request) {
            return new ArtifactStructure(
                    "gen-artifacts-1",
                    new ArtifactIdentity(request.artifactId(), "java.class", "root",
                            "OrderService", "com.example.OrderService", "An order service",
                            null, "stub-plugin"),
                    List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                    Confidence.EXACT);
        }

        @Override
        public ClusterPacket clusterForArtifact(ClusterForArtifactRequest request) {
            return stubEmptyClusterPacket();
        }

        @Override
        public ClusterPacket describeCluster(DescribeClusterRequest request) {
            return stubEmptyClusterPacket();
        }

        @Override
        public ClusterPacket listClusters(ListClustersRequest request) {
            return stubEmptyClusterPacket();
        }

        @Override
        public RetrievalService.TracePathResult trace(String fromArtifactId, String toArtifactId) {
            return new RetrievalService.TracePathResult("FRESH",
                    List.of(List.of(fromArtifactId, toArtifactId)),
                    List.of());
        }

        @Override
        public RetrievalService.TraverseResult traverse(RetrievalService.TraverseQuery query) {
            return new RetrievalService.TraverseResult("FRESH", List.of(), false, List.of());
        }

        @Override
        public ImpactResult impact(ImpactQuery query) {
            return new ImpactResult(
                    query.artifactId() != null ? query.artifactId() : "unknown",
                    List.of(),
                    GenerationFreshnessState.CURRENT,
                    null,
                    List.of());
        }

        @Override
        public FlowExplanationResult explainFlow(FlowExplanationQuery query) {
            return new FlowExplanationResult(
                    query.entryArtifactId() != null ? query.entryArtifactId() : "unknown",
                    "gen-1",
                    GenerationFreshnessState.CURRENT,
                    "Explain flow for " + query.entryArtifactId(),
                    List.of(),
                    null,
                    List.of());
        }

        @Override
        public ArchitectureOverview getArchitecture() {
            return new ArchitectureOverview(
                    ArchitectureOverview.STATUS_OK,
                    new ArchitectureOverview.Generation("gen-artifacts-1", null, null),
                    new ArchitectureOverview.Totals(0L, 0L, 0, 0, 0, 0),
                    new ArchitectureOverview.CountList(List.of(), false, 0),
                    new ArchitectureOverview.CountList(List.of(), false, 0),
                    new ArchitectureOverview.CountList(List.of(), false, 0),
                    new ArchitectureOverview.RootList(Map.of(), false, 0),
                    new ArchitectureOverview.AnchorList(List.of(), false, 0),
                    new ArchitectureOverview.AnchorList(List.of(), false, 0),
                    new ArchitectureOverview.AnchorList(List.of(), false, 0),
                    new ArchitectureOverview.AnchorList(List.of(), false, 0),
                    new ArchitectureOverview.TestsSummary(0L, 0L, 0.0, 0.0),
                    new ArchitectureOverview.ClustersSummary(
                            0, List.of(), false, 0, ArchitectureOverview.CLUSTERING_NOT_INDEXED,
                            io.effective.retrieval.core.api.model.ClusteringDiagnosticCodes
                                    .NOT_INDEXED_RECOMMENDED_ACTION),
                    new ArchitectureOverview.UncertaintySummary(Map.of(), List.of(), false, 0),
                    ArchitectureOverview.ModuleSpine.EMPTY,
                ArchitectureOverview.ScheduledEntrypoints.EMPTY);
        }

        @Override
        public ArchitectureOverview getArchitecture(Path projectRoot) {
            return getArchitecture();
        }

        @Override
        public TestCoverageView coveragePage(String subjectId, Path root,
                io.effective.retrieval.core.runtime.coverage.CoveragePageRequest request) {
            return getTestCoverage(subjectId, root);
        }

        @Override
        public TestCoverageView getTestCoverage(String subjectId) {
            return new TestCoverageView(
                    TestCoverageView.STATUS_OK, subjectId, "java.class", "callers",
                    List.of(),
                    new TestCoverageView.Notes(0, 0, 0, 0),
                    false, 0, null);
        }

        @Override
        public TestCoverageView getTestCoverage(String subjectId, Path projectRoot) {
            return getTestCoverage(subjectId);
        }

        @Override
        public FixContextPacket assembleFixContext(String subjectId) {
            return new FixContextPacket(
                    FixContextPacket.STATUS_OK,
                    null,
                    new FixContextPacket.NeighborList(List.of(), false, 0, null),
                    new FixContextPacket.NeighborList(List.of(), false, 0, null),
                    new TestCoverageView(TestCoverageView.STATUS_OK, subjectId, "java.method",
                            "callers", List.of(),
                            new TestCoverageView.Notes(0, 0, 0, 0),
                            false, 0, null),
                    false,
                    new FixContextPacket.FileList(List.of(), false, 0, null),
                    new FixContextPacket.FileList(List.of(), false, 0, null),
                    new FixContextPacket.Uncertainty(0, 0, 0, 0),
                    null,
                    null,
                    FixContextPacket.CrossModule.EMPTY, null, null);
        }

        @Override
        public FixContextPacket assembleFixContext(String subjectId, Path projectRoot) {
            return assembleFixContext(subjectId);
        }

        /**
         * Feature 149: stub answer for {@code get-fragment} command tests.
         * Returns a deterministic {@link FragmentResult} with the given artifactId and a canned content.
         */
        @Override
        public FragmentResult getCodeFragment(Path projectRoot, String artifactId,
                Integer evidenceIndex, int contextLines) {
            // Return a valid stub result (success path with canned content and provenance note)
            return new FragmentResult(
                    artifactId,
                    "gen-artifacts-1",
                    "src/main/java/com/example/Stub.java",
                    1,
                    3,
                    evidenceIndex != null ? evidenceIndex : 0,
                    "// stub fragment line 1\n// stub fragment line 2\n// stub fragment line 3",
                    false,
                    "Content reflects the current working tree and may differ from the indexed generation.",
                    List.of());
        }

        // --- helpers ---

        /** Exposed for parity tests that need to construct the MCP payload independently. */
        public static AgentNavigationResponse<RankedResult> stubSearchResponsePublic() {
            return stubSearchResponse();
        }

        private static AgentNavigationResponse<RankedResult> stubSearchResponse() {
            RankedResult result = new RankedResult(
                    KNOWN_ARTIFACT_ID, KNOWN_ARTIFACT_ID,
                    "OrderService", "com.example.OrderService",
                    MatchPhase.EXACT, 1, 1.0,
                    List.of("qualifiedName"),
                    "src/main/java/com/example/OrderService.java:L1-L20",
                    true, "Exact match", Confidence.EXACT);
            return new AgentNavigationResponse<>(
                    "gen-search-1", List.of(result), "1 result(s)",
                    List.of(KNOWN_ARTIFACT_ID), false, 512, null, List.of(),
                    ResponseConfidenceCalculator.fromRankedResults(List.of(result)));
        }

        private static ClusterPacket stubEmptyClusterPacket() {
            // Clustering is not enabled; return the canonical empty packet
            return new ClusterPacket(
                    null, null, null,
                    List.of(), List.of(), List.of(),
                    null, null,
                    List.of(), List.of(), List.of(), List.of(),
                    Confidence.INFERRED);
        }
    }
}
