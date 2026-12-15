package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.contract.RetrievalEnvelope;
import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.FlowExplanationQuery;
import io.effective.retrieval.core.api.model.FlowExplanationResult;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Records the real dispatch boundary and stops before retrieval or writes. */
final class CliOptionProbe extends CliTestFixture.StubFacade {
    record Call(String operation, List<Object> arguments) {}
    final List<Call> calls = new ArrayList<>();

    private RuntimeException reached(String operation, Object... arguments) {
        calls.add(new Call(operation, Collections.unmodifiableList(new ArrayList<>(Arrays.asList(arguments)))));
        return new BoundaryReached(operation);
    }

    private static final class BoundaryReached extends RuntimeException {
        BoundaryReached(String operation) {
            super("434 boundary reached: " + operation);
        }
    }

    CliTestFixture.Invocation invoke(String... argv) {
        calls.clear();
        return CliTestFixture.run(this, argv);
    }

    Call accepted(String operation, String... argv) throws Exception {
        var invocation = invoke(argv);
        assertThat(calls).as("argv=%s, stderr=%s", Arrays.toString(argv), invocation.stderr())
                .extracting(Call::operation).containsExactly(operation);
        assertThat(invocation.exitCode()).isEqualTo(1);
        String message = "434 boundary reached: " + operation;
        assertThat(invocation.stderr()).isEqualTo("Command failed: " + message + System.lineSeparator());
        boolean json = true;
        for (int i = 0; i < argv.length - 1; i++) {
            if (argv[i].equals("--format")) {
                json = argv[i + 1].isBlank() || argv[i + 1].equalsIgnoreCase("json");
                break;
            }
        }
        if (json) {
            var payload = new ObjectMapper().readTree(invocation.stdout());
            assertThat(payload.size()).isEqualTo(3);
            assertThat(payload.path("ok").asBoolean()).isFalse();
            assertThat(payload.path("command").asText()).isEqualTo(argv[0]);
            assertThat(payload.path("message").asText()).isEqualTo(message);
        } else {
            assertThat(invocation.stdout()).isEmpty();
        }
        return calls.getFirst();
    }

    void rejected(String message, String... argv) {
        var invocation = invoke(argv);
        assertThat(invocation.exitCode()).as("stderr=%s", invocation.stderr()).isEqualTo(2);
        assertThat(invocation.stderr()).isEqualTo(message + System.lineSeparator());
        assertThat(invocation.stdout()).isEmpty();
        assertThat(calls).isEmpty();
    }

    @Override
    public RetrievalStatus index(Path projectRoot, boolean force) {
        throw reached("index", projectRoot, force);
    }

    @Override
    public RetrievalStatus status() {
        throw reached("status");
    }

    @Override
    public RetrievalStatus switchProject(Path projectRoot) {
        throw reached("switchProject", projectRoot);
    }

    @Override
    public AgentNavigationResponse<RankedResult> searchForAgent(
            String query, String kindFilter, String moduleFilter, RetrievalControls controls) {
        throw reached("searchForAgent", query, kindFilter, moduleFilter, controls);
    }

    @Override
    public AgentNavigationResponse<RankedResult> searchForAgent(
            String query, String kindFilter, String moduleFilter, RetrievalControls controls, String cursor) {
        throw reached("searchForAgent", query, kindFilter, moduleFilter, controls, cursor);
    }

    @Override
    public AgentNavigationResponse<RankedResult> searchForAgent(
            String query, String kindFilter, String moduleFilter, RetrievalControls controls, String cursor, boolean invalidTestScope) {
        throw reached("searchForAgent", query, kindFilter, moduleFilter, controls, cursor, invalidTestScope);
    }

    @Override
    public AgentNavigationResponse<RankedResult> searchForAgent(
            String query, String kindFilter, String moduleFilter, RetrievalControls controls, String cursor, boolean invalidTestScope, boolean invalidMinConfidence, boolean invalidPhase) {
        throw reached("searchForAgent", query, kindFilter, moduleFilter, controls, cursor, invalidTestScope, invalidMinConfidence, invalidPhase);
    }

    @Override
    public RetrievalEnvelope<Artifact> get(String artifactId) {
        throw reached("get", artifactId);
    }

    @Override
    public io.effective.retrieval.core.api.model.structure.ArtifactStructure describeStructure(
            io.effective.retrieval.core.runtime.structure.StructureRequest request) {
        throw reached("describeStructure", request);
    }

    @Override
    public io.effective.retrieval.core.api.model.cluster.ClusterPacket clusterForArtifact(
            io.effective.retrieval.core.runtime.cluster.ClusterForArtifactRequest request) {
        throw reached("clusterForArtifact", request);
    }

    @Override
    public io.effective.retrieval.core.api.model.cluster.ClusterPacket describeCluster(
            io.effective.retrieval.core.runtime.cluster.DescribeClusterRequest request) {
        throw reached("describeCluster", request);
    }

    @Override
    public io.effective.retrieval.core.api.model.cluster.ClusterPacket listClusters(
            io.effective.retrieval.core.runtime.cluster.ListClustersRequest request) {
        throw reached("listClusters", request);
    }

    @Override
    public io.effective.retrieval.core.runtime.architecture.ArchitectureOverview getArchitecture() {
        throw reached("getArchitecture");
    }

    @Override
    public io.effective.retrieval.core.runtime.architecture.ArchitectureOverview getArchitecture( Path projectRoot) {
        throw reached("getArchitecture", projectRoot);
    }

    @Override
    public io.effective.retrieval.core.runtime.coverage.TestCoverageView coveragePage(String subjectId, Path projectRoot,
            io.effective.retrieval.core.runtime.coverage.CoveragePageRequest request) {
        throw reached("coveragePage", subjectId, projectRoot, request.cursor());
    }

    @Override
    public io.effective.retrieval.core.runtime.coverage.TestCoverageView getTestCoverage(String subjectId) {
        throw reached("getTestCoverage", subjectId);
    }

    @Override
    public io.effective.retrieval.core.runtime.coverage.TestCoverageView getTestCoverage(
            String subjectId, Path projectRoot) {
        throw reached("getTestCoverage", subjectId, projectRoot);
    }

    @Override
    public io.effective.retrieval.core.runtime.fixcontext.risk.RiskBlock risk(String subjectId) {
        throw reached("risk", subjectId);
    }

    @Override
    public io.effective.retrieval.core.runtime.fixcontext.risk.RiskBlock risk(String subjectId, Path projectRoot) {
        throw reached("risk", subjectId, projectRoot);
    }

    @Override
    public io.effective.retrieval.core.runtime.context.RelatedContextResponse assembleRelatedContext(
            io.effective.retrieval.core.runtime.context.RelatedContextRequest request) {
        throw reached("assembleRelatedContext", request);
    }

    @Override
    public io.effective.retrieval.core.runtime.context.RelatedContextResponse assembleRelatedContext(
            io.effective.retrieval.core.runtime.context.RelatedContextRequest request, Path projectRoot) {
        throw reached("assembleRelatedContext", request, projectRoot);
    }

    @Override
    public io.effective.retrieval.core.api.model.review.ReviewPacket assembleReviewContext(
            String role, java.util.List<io.effective.retrieval.core.api.model.review.ReviewTarget> targets, java.util.List<io.effective.retrieval.core.api.model.review.ReviewFragment> fragments, io.effective.retrieval.core.api.model.review.ReviewControls controls, io.effective.retrieval.core.api.model.review.ReviewExecution execution, String cursor) {
        throw reached("assembleReviewContext", role, targets, fragments, controls, execution, cursor);
    }

    @Override
    public io.effective.retrieval.core.api.model.review.ReviewPacket assembleReviewContext(
            String role, java.util.List<io.effective.retrieval.core.api.model.review.ReviewTarget> targets, java.util.List<io.effective.retrieval.core.api.model.review.ReviewFragment> fragments, io.effective.retrieval.core.api.model.review.ReviewControls controls, io.effective.retrieval.core.api.model.review.ReviewExecution execution, String cursor, Path projectRoot) {
        throw reached("assembleReviewContext", role, targets, fragments, controls, execution, cursor, projectRoot);
    }

    @Override
    public io.effective.retrieval.core.runtime.fixcontext.FixContextPacket assembleFixContext(
            String subjectId, Integer tokenBudget, io.effective.retrieval.core.runtime.fixcontext.Intent intent) {
        throw reached("assembleFixContext", subjectId, tokenBudget, intent);
    }

    @Override
    public io.effective.retrieval.core.runtime.fixcontext.FixContextPacket assembleFixContext(
            String subjectId, Integer tokenBudget, io.effective.retrieval.core.runtime.fixcontext.Intent intent, Path projectRoot) {
        throw reached("assembleFixContext", subjectId, tokenBudget, intent, projectRoot);
    }

    @Override
    public io.effective.retrieval.core.runtime.validate.ValidationResult validateRefactoring(
            String subjectId, String changeType, String newName, String newSignature, String newPath, boolean includeInferred) {
        throw reached("validateRefactoring", subjectId, changeType, newName, newSignature, newPath, includeInferred);
    }

    @Override
    public io.effective.retrieval.core.runtime.validate.ValidationResult validateRefactoring(
            String subjectId, String changeType, String newName, String newSignature, String newPath, boolean includeInferred, Path projectRoot) {
        throw reached("validateRefactoring", subjectId, changeType, newName, newSignature, newPath, includeInferred, projectRoot);
    }

    @Override
    public io.effective.retrieval.core.runtime.recommendtests.RecommendTestsResult recommendTests(
            java.util.List<String> artifactIds, boolean includeExtended, int maxTestsPerTier) {
        throw reached("recommendTests", artifactIds, includeExtended, maxTestsPerTier);
    }

    @Override
    public io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedResult findUnreferenced(
            io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedRequest request) {
        throw reached("findUnreferenced", request);
    }

    @Override
    public io.effective.retrieval.core.api.model.claims.ClaimBatchResult checkFacts(
            java.util.List<io.effective.retrieval.core.api.model.claims.FactClaim> claims) {
        throw reached("checkFacts", claims);
    }

    @Override
    public io.effective.retrieval.core.api.model.smell.DetectSmellsResult detectSmells(
            io.effective.retrieval.core.runtime.smells.DetectSmellsRequest request) {
        throw reached("detectSmells", request);
    }

    @Override
    public io.effective.retrieval.core.runtime.stacktrace.StackTraceExplainResult explainStackTrace(
            String stackTrace, long rawSizeBytes) {
        throw reached("explainStackTrace", stackTrace, rawSizeBytes);
    }

    @Override
    public io.effective.retrieval.core.runtime.recommendtests.RecommendTestsResult recommendTests(
            java.util.List<String> artifactIds, boolean includeExtended, int maxTestsPerTier, Path projectRoot) {
        throw reached("recommendTests", artifactIds, includeExtended, maxTestsPerTier, projectRoot);
    }

    @Override
    public io.effective.retrieval.core.runtime.source.FragmentResult getCodeFragment(
            Path projectRoot, String artifactId, Integer evidenceIndex, int contextLines) {
        throw reached("getCodeFragment", projectRoot, artifactId, evidenceIndex, contextLines);
    }

    @Override
    public RetrievalStatus exportSnapshot(Path bundleTarget) {
        throw reached("exportSnapshot", bundleTarget);
    }

    @Override
    public RetrievalStatus importSnapshot(Path bundleSource, boolean overwrite) {
        throw reached("importSnapshot", bundleSource, overwrite);
    }

    @Override
    public RetrievalService.TraverseResult traverse(RetrievalService.TraverseQuery query) {
        throw reached("traverse", query);
    }

    @Override
    public RetrievalService.TracePathResult trace(String fromArtifactId, String toArtifactId) {
        throw reached("trace", fromArtifactId, toArtifactId);
    }

    @Override
    public ImpactResult impact(ImpactQuery query) {
        throw reached("impact", query);
    }

    @Override
    public io.effective.retrieval.core.api.model.structural.StructuralSearchOutcome structuralSearch(
            io.effective.retrieval.core.api.model.structural.StructuralSearchRequest request) {
        throw reached("structuralSearch", request);
    }

    @Override
    public io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolOutcome resolveSymbol(
            io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolRequest request) {
        throw reached("resolveSymbol", request);
    }

    @Override
    public FlowExplanationResult explainFlow(FlowExplanationQuery query) {
        throw reached("explainFlow", query);
    }

    @Override
    public io.effective.retrieval.core.runtime.explain.ProofTrace explainRelated(
            io.effective.retrieval.core.runtime.explain.ExplainRelatedRequest request) {
        throw reached("explainRelated", request);
    }

    @Override
    public io.effective.retrieval.core.runtime.trace.EntrypointTraceResult traceFromEntrypoint(
            String entrypoint, String method, io.effective.retrieval.core.api.model.RetrievalControls controls, String cursor) {
        throw reached("traceFromEntrypoint", entrypoint, method, controls, cursor);
    }

    @Override
    public io.effective.retrieval.core.runtime.trace.TableTraceResult traceFromTable(
            String tableName, io.effective.retrieval.core.api.model.RetrievalControls controls, String cursor) {
        throw reached("traceFromTable", tableName, controls, cursor);
    }
}
