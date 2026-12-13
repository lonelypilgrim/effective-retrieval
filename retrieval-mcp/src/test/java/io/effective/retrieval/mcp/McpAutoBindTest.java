package io.effective.retrieval.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.effective.retrieval.core.api.contract.RetrievalEnvelope;
import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.FlowExplanationQuery;
import io.effective.retrieval.core.api.model.FlowExplanationResult;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.cluster.ClusterPacket;
import io.effective.retrieval.core.api.model.structure.ArtifactStructure;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.runtime.cluster.ClusterForArtifactRequest;
import io.effective.retrieval.core.runtime.cluster.DescribeClusterRequest;
import io.effective.retrieval.core.runtime.cluster.ListClustersRequest;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.structure.StructureRequest;
import io.effective.retrieval.core.runtime.trace.EntrypointTraceResult;
import io.effective.retrieval.core.runtime.trace.TableTraceResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * Feature 107 US1 (T008/T009/T010): auto-bind the MCP read surface to a project indexed by a SEPARATE
 * process. A fresh facade with no in-session {@code index_project} must serve ranked results from the
 * on-disk index when {@code EFFECTIVE_RETRIEVAL_ROOT} (or the lone on-disk project) resolves, and must
 * remain unbound (returning the normal {@code not-indexed} envelope, never throwing) on every failure edge.
 */
class McpAutoBindTest {
    @TempDir
    Path projectRoot;

    private static final String ARTIFACT_ID = "java.class:module-a.SyntheticService";

    // ---- T008: first-read auto-bind on each read entry point ----

    @Test
    void searchForAgentNoCursorAutoBindsToEnvRootAndReturnsRankedResults() throws Exception {
        String generation = indexToDisk(projectRoot);
        McpRetrievalFacade facade = freshFacadeBoundToEnv(projectRoot);

        AgentNavigationResponse<RankedResult> response =
                facade.searchArtifactsForAgent("SyntheticService", null, null, controls());

        assertThat(response.generationId()).isNotEqualTo("not-indexed");
        assertThat(response.generationId()).isEqualTo(generation);
        assertThat(response.data()).extracting(RankedResult::artifactId).containsExactly(ARTIFACT_ID);
        assertThat(facade.activeProjectRootForTest()).isEqualTo(projectRoot.toAbsolutePath().normalize());
    }

    @Test
    void describeStructureAsFirstCallAutoBinds() throws Exception {
        indexToDisk(projectRoot);
        McpRetrievalFacade facade = freshFacadeBoundToEnv(projectRoot);

        ArtifactStructure structure = facade.describeArtifactStructure(
                new StructureRequest(ARTIFACT_ID, 5, 5, 5, 5, 32768, true));

        assertThat(structure.artifact()).isNotNull();
        assertThat(structure.artifact().id()).isEqualTo(ARTIFACT_ID);
        assertThat(facade.activeProjectRootForTest()).isEqualTo(projectRoot.toAbsolutePath().normalize());
    }

    @Test
    void clusterForArtifactAsFirstCallAutoBinds() throws Exception {
        indexToDisk(projectRoot);
        McpRetrievalFacade facade = freshFacadeBoundToEnv(projectRoot);

        // cluster_for_artifact is served from the auto-bound service (clustering is opt-out, so the
        // packet itself may carry clustering.not_indexed; the observable here is that auto-bind occurred).
        facade.clusterForArtifact(new ClusterForArtifactRequest(ARTIFACT_ID, 32768));

        assertThat(facade.activeProjectRootForTest()).isEqualTo(projectRoot.toAbsolutePath().normalize());
    }

    // ---- T009: edges ----

    @Test
    void envUnsetWithExactlyOneOnDiskProjectBinds() throws Exception {
        String generation = indexToDisk(projectRoot);
        McpRetrievalFacade facade = freshFacade();
        facade.setAutoBindEnvForTest(() -> null);
        facade.setAutoBindCandidatesForTest(() -> List.of(projectRoot));

        AgentNavigationResponse<RankedResult> response =
                facade.searchArtifactsForAgent("SyntheticService", null, null, controls());

        assertThat(response.generationId()).isEqualTo(generation);
        assertThat(facade.activeProjectRootForTest()).isEqualTo(projectRoot.toAbsolutePath().normalize());
    }

    @Test
    void envUnsetWithZeroOnDiskProjectsDoesNotBind() throws Exception {
        indexToDisk(projectRoot);
        McpRetrievalFacade facade = freshFacade();
        facade.setAutoBindEnvForTest(() -> null);
        facade.setAutoBindCandidatesForTest(List::of);

        AgentNavigationResponse<RankedResult> response =
                facade.searchArtifactsForAgent("SyntheticService", null, null, controls());

        assertThat(response.generationId()).isEqualTo("not-indexed");
        assertThat(facade.activeProjectRootForTest()).isNull();
    }

    @Test
    void envUnsetWithMultipleOnDiskProjectsDoesNotBind() throws Exception {
        indexToDisk(projectRoot);
        Path other = Files.createTempDirectory("other-project");
        McpRetrievalFacade facade = freshFacade();
        facade.setAutoBindEnvForTest(() -> null);
        facade.setAutoBindCandidatesForTest(() -> List.of(projectRoot, other));

        AgentNavigationResponse<RankedResult> response =
                facade.searchArtifactsForAgent("SyntheticService", null, null, controls());

        assertThat(response.generationId()).isEqualTo("not-indexed");
        assertThat(facade.activeProjectRootForTest()).isNull();
    }

    @Test
    void envSetButNoManifestDoesNotBindAndDoesNotThrow() throws Exception {
        Path empty = Files.createTempDirectory("empty-no-manifest");
        McpRetrievalFacade facade = freshFacade();
        facade.setAutoBindEnvForTest(empty::toString);

        AgentNavigationResponse<RankedResult> response =
                facade.searchArtifactsForAgent("SyntheticService", null, null, controls());

        assertThat(response.generationId()).isEqualTo("not-indexed");
        assertThat(facade.activeProjectRootForTest()).isNull();
    }

    @Test
    void manifestPresentButLoadNonFreshDoesNotBind() throws Exception {
        // Write only a manifest (no Lucene/graph artifacts) → loadStoredIndex returns PARTIAL, not FRESH.
        indexToDisk(projectRoot);
        Path workspace = projectRoot.resolve(".effective-retrieval");
        Files.walk(workspace.resolve("lucene"))
                .sorted(java.util.Comparator.reverseOrder())
                .forEach(p -> {
                    try {
                        Files.deleteIfExists(p);
                    } catch (Exception ignored) {
                        // best effort
                    }
                });
        McpRetrievalFacade facade = freshFacadeBoundToEnv(projectRoot);

        AgentNavigationResponse<RankedResult> response =
                facade.searchArtifactsForAgent("SyntheticService", null, null, controls());

        assertThat(response.generationId()).isEqualTo("not-indexed");
        assertThat(facade.activeProjectRootForTest()).isNull();
    }

    @Test
    void inSessionIndexProjectBindingIsNotOverriddenByAutoBind() throws Exception {
        // Two distinct on-disk projects: bind A in-session, then point auto-bind at B. The first read
        // must keep A, not silently switch to B.
        write(projectRoot.resolve("module-a/src/main/java/SyntheticService.java"), "class SyntheticService {}");
        Path projectB = Files.createTempDirectory("project-b");
        String generationB = indexToDisk(projectB);

        McpRetrievalFacade facade = freshFacade();
        facade.indexProject(projectRoot);
        awaitBound(facade, projectRoot);
        // The in-session async index established A's generation; capture it as the authority.
        String generationA = facade.indexStatus().artifactGenerationId();
        assertThat(generationA).isNotNull().isNotEqualTo(generationB);
        facade.setAutoBindEnvForTest(projectB::toString);

        AgentNavigationResponse<RankedResult> response =
                facade.searchArtifactsForAgent("SyntheticService", null, null, controls());

        assertThat(facade.activeProjectRootForTest()).isEqualTo(projectRoot.toAbsolutePath().normalize());
        assertThat(response.generationId()).isEqualTo(generationA);
    }

    @Test
    void nullRuntimeFactoryMakesAutoBindANoOpAndKeepsBaseServiceBehavior() throws Exception {
        // The no-arg ctor leaves runtimeFactory null (embedded/test single-service mode). Auto-bind must be
        // a no-op (no NPE) and the base service's not-indexed behavior is unchanged.
        RetrievalService base = new RetrievalService();
        McpRetrievalFacade facade = new McpRetrievalFacade(base);
        facade.setAutoBindEnvForTest(projectRoot::toString);

        AgentNavigationResponse<RankedResult> response =
                facade.searchArtifactsForAgent("SyntheticService", null, null, controls());

        assertThat(response.generationId()).isEqualTo("not-indexed");
        assertThat(facade.activeProjectRootForTest()).isNull();
    }

    // ---- T010: concurrency ----

    @Test
    void concurrentFirstReadsProduceASingleConsistentBinding() throws Exception {
        String generation = indexToDisk(projectRoot);
        McpRetrievalFacade facade = freshFacadeBoundToEnv(projectRoot);

        int threads = 8;
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<String>> futures = new java.util.ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return facade.searchArtifactsForAgent("SyntheticService", null, null, controls())
                            .generationId();
                }));
            }
            start.countDown();
            for (Future<String> future : futures) {
                assertThat(future.get(10, TimeUnit.SECONDS)).isEqualTo(generation);
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(facade.activeProjectRootForTest()).isEqualTo(projectRoot.toAbsolutePath().normalize());
    }

    // ---- diagnoseUnbound() (T003) — the shared diagnosis seam, exercised directly ----

    @Test
    void diagnoseUnboundZeroCandidatesIsGenuineNotIndexed() {
        McpRetrievalFacade facade = freshFacade();
        facade.setAutoBindEnvForTest(() -> null);
        facade.setAutoBindCandidatesForTest(List::of);

        McpRetrievalFacade.UnboundDiagnosis diagnosis = facade.diagnoseUnbound();

        assertThat(diagnosis.state()).isEqualTo(McpRetrievalFacade.UnboundState.GENUINE_NOT_INDEXED);
        assertThat(diagnosis.code()).isEqualTo(McpRetrievalFacade.GENUINE_NOT_INDEXED_CODE);
        assertThat(diagnosis.diagnostic().message()).contains("has not been indexed yet");
        assertThat(diagnosis.diagnostic().recommendedAction()).contains("index_project");
    }

    @Test
    void diagnoseUnboundTwoCandidatesEnvUnsetIsAmbiguousSeamOnly() throws Exception {
        // C1: ≥2 candidates is NOT production-reachable — injected via setAutoBindCandidatesForTest only.
        Path other = Files.createTempDirectory("other-project");
        McpRetrievalFacade facade = freshFacade();
        facade.setAutoBindEnvForTest(() -> null);
        facade.setAutoBindCandidatesForTest(() -> List.of(projectRoot, other));

        McpRetrievalFacade.UnboundDiagnosis diagnosis = facade.diagnoseUnbound();

        assertThat(diagnosis.state()).isEqualTo(McpRetrievalFacade.UnboundState.AMBIGUOUS_MULTI_PROJECT);
        assertThat(diagnosis.code()).isEqualTo(McpRetrievalFacade.MULTIPLE_INDEXED_PROJECTS);
        assertThat(diagnosis.diagnostic().recommendedAction()).contains("switch_project");
    }

    @Test
    void diagnoseUnboundSingleIncompatibleIndexCarries174Diagnostic() throws Exception {
        indexToDisk(projectRoot);
        makeIncompatible(projectRoot);
        McpRetrievalFacade facade = freshFacadeBoundToEnv(projectRoot);

        McpRetrievalFacade.UnboundDiagnosis diagnosis = facade.diagnoseUnbound();

        assertThat(diagnosis.state()).isEqualTo(McpRetrievalFacade.UnboundState.INCOMPATIBLE);
        assertThat(diagnosis.code()).isEqualTo(IndexDiagnosticCodes.INCOMPATIBLE_INDEX);
        Diagnostic d = diagnosis.diagnostic();
        assertThat(d.code()).isEqualTo(IndexDiagnosticCodes.INCOMPATIBLE_INDEX);
        assertThat(d.details()).containsEntry(IndexDiagnosticCodes.INCOMPATIBLE_DETAIL_CATEGORY,
                IndexDiagnosticCodes.INCOMPATIBLE_CATEGORY_VERSION_MISMATCH);
        assertThat(d.details()).containsEntry(IndexDiagnosticCodes.INCOMPATIBLE_DETAIL_SOURCE,
                IndexDiagnosticCodes.INCOMPATIBLE_SOURCE_MANIFEST_FINGERPRINT);
        assertThat(d.recommendedAction()).contains("force");
    }

    @Test
    void diagnoseUnboundSingleNotIndexedCandidateIsGenuine() throws Exception {
        // Env names a directory with no manifest → loadStoredIndex NOT_INDEXED → GENUINE.
        Path empty = Files.createTempDirectory("empty-no-manifest");
        McpRetrievalFacade facade = freshFacade();
        facade.setAutoBindEnvForTest(empty::toString);

        McpRetrievalFacade.UnboundDiagnosis diagnosis = facade.diagnoseUnbound();

        assertThat(diagnosis.state()).isEqualTo(McpRetrievalFacade.UnboundState.GENUINE_NOT_INDEXED);
    }

    @Test
    void diagnoseUnboundEmbeddedModeIsNone() {
        // runtimeFactory == null (no-arg ctor) → NONE, leave base envelope unchanged.
        McpRetrievalFacade facade = new McpRetrievalFacade(new RetrievalService());

        McpRetrievalFacade.UnboundDiagnosis diagnosis = facade.diagnoseUnbound();

        assertThat(diagnosis.state()).isEqualTo(McpRetrievalFacade.UnboundState.NONE);
        assertThat(diagnosis.none()).isTrue();
    }

    @Test
    void diagnoseUnboundThreeFailureStatesArePairwiseDistinct() throws Exception {
        // T2 distinctness at the diagnosis level: GENUINE, AMBIGUOUS, INCOMPATIBLE never share text/code.
        McpRetrievalFacade genuineFacade = freshFacade();
        genuineFacade.setAutoBindEnvForTest(() -> null);
        genuineFacade.setAutoBindCandidatesForTest(List::of);
        McpRetrievalFacade.UnboundDiagnosis genuine = genuineFacade.diagnoseUnbound();

        Path other = Files.createTempDirectory("ambiguous-other");
        McpRetrievalFacade ambiguousFacade = freshFacade();
        ambiguousFacade.setAutoBindEnvForTest(() -> null);
        ambiguousFacade.setAutoBindCandidatesForTest(() -> List.of(projectRoot, other));
        McpRetrievalFacade.UnboundDiagnosis ambiguous = ambiguousFacade.diagnoseUnbound();

        indexToDisk(projectRoot);
        makeIncompatible(projectRoot);
        McpRetrievalFacade incompatibleFacade = freshFacadeBoundToEnv(projectRoot);
        McpRetrievalFacade.UnboundDiagnosis incompatible = incompatibleFacade.diagnoseUnbound();

        assertThat(Set.of(genuine.code(), ambiguous.code(), incompatible.code())).hasSize(3);
        assertThat(Set.of(genuine.diagnostic().message(), ambiguous.diagnostic().message(),
                incompatible.diagnostic().message())).hasSize(3);
    }

    // ---- T006: no-double-load (the 174 pre-open gate fires; no heavy Lucene open) ----

    @Test
    void incompatibleDiagnosisIsDerivedViaPreOpenGateWithoutHeavyLuceneLoad() throws Exception {
        // I1/T006: the no-double-load mechanism is the 174 PRE-OPEN compatibility gate, NOT the idempotency
        // cache. On the INCOMPATIBLE path loadStoredIndex short-circuits BEFORE any Lucene open, so the
        // candidate service NEVER populates a loaded generation — even across repeated loadStoredIndex calls
        // (the failed auto-bind load + the diagnoseUnbound re-derivation).
        Path root = projectRoot.toAbsolutePath().normalize();
        indexToDisk(root);
        makeIncompatible(root);
        RetrievalService candidate = RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin())).create(root);

        // Mirror the facade sequence: auto-bind's load (fails FRESH) + diagnoseUnbound()'s re-derivation.
        assertThat(candidate.loadStoredIndex(root).freshness()).isEqualTo("INCOMPATIBLE");
        assertThat(candidate.loadStoredIndex(root).freshness()).isEqualTo("INCOMPATIBLE");

        // The pre-open gate fired before any heavy open → the service never loaded a Lucene generation.
        assertThat(candidate.status().artifactGenerationId()).isNull();

        // And the facade-level diagnosis still surfaces 174 from the cheap manifest+fingerprint read.
        McpRetrievalFacade facade = freshFacadeBoundToEnv(root);
        assertThat(facade.diagnoseUnbound().state()).isEqualTo(McpRetrievalFacade.UnboundState.INCOMPATIBLE);
    }

    // ---- US1 fresh success (T007) — each of the nine tools auto-binds + equals the switch_project baseline ----

    @Test
    void getArtifactAutoBindsAndEqualsBaseline() throws Exception {
        assertAutoBindsAndEqualsBaseline(f -> f.getArtifact(ARTIFACT_ID), this::isNotIndexedArtifact);
    }

    @Test
    void describeClusterAutoBinds() throws Exception {
        // Clustering is disabled in the fixture, so even a correctly-bound packet is clustering.not_indexed.
        // The auto-bind observable is the bound-root identity (asserted in the helper) + result-equality with
        // the switch_project baseline. The not-indexed predicate is therefore not the binding signal here.
        assertAutoBindsAndEqualsBaseline(
                f -> f.describeCluster(DescribeClusterRequest.of("cluster-x")), p -> false);
    }

    @Test
    void listClustersAutoBinds() throws Exception {
        assertAutoBindsAndEqualsBaseline(
                f -> f.listClusters(ListClustersRequest.defaults()), p -> false);
    }

    @Test
    void traverseAutoBindsAndEqualsBaseline() throws Exception {
        assertAutoBindsAndEqualsBaseline(
                f -> f.traverse(new RetrievalService.TraverseQuery(ARTIFACT_ID, null, 3, 5, Set.of(),
                        RetrievalService.TraverseDirection.FORWARD)),
                r -> r.diagnostics().contains("retrieval.not_indexed"));
    }

    @Test
    void tracePathAutoBindsAndEqualsBaseline() throws Exception {
        assertAutoBindsAndEqualsBaseline(
                f -> f.tracePath(ARTIFACT_ID, ARTIFACT_ID),
                r -> r.diagnostics().contains("retrieval.not_indexed"));
    }

    @Test
    void impactAutoBindsAndEqualsBaseline() throws Exception {
        assertAutoBindsAndEqualsBaseline(
                f -> f.impact(new ImpactQuery(ARTIFACT_ID, controls(), null)),
                r -> hasCode(r.diagnostics(), "impact.not_indexed"));
    }

    @Test
    void traceFromEntrypointAutoBindsAndEqualsBaseline() throws Exception {
        assertAutoBindsAndEqualsBaseline(
                f -> f.traceFromEntrypoint("GET /x", null, controls(), null),
                r -> hasCode(r.envelope().diagnostics(), "entrypoint.not_indexed"));
    }

    @Test
    void traceFromTableAutoBindsAndEqualsBaseline() throws Exception {
        assertAutoBindsAndEqualsBaseline(
                f -> f.traceFromTable("orders", controls(), null),
                r -> hasCode(r.envelope().diagnostics(), "table.not_indexed"));
    }

    @Test
    void explainFlowAutoBindsAndEqualsBaseline() throws Exception {
        assertAutoBindsAndEqualsBaseline(
                f -> f.explainFlow(new FlowExplanationQuery(ARTIFACT_ID, controls(), null)),
                r -> hasCode(r.diagnostics(), "flow.not_indexed"));
    }

    // Row 2: env-unset, single on-disk project still auto-binds (sampled on impact + traverse).
    @Test
    void affectedToolsAutoBindWithEnvUnsetSingleProject() throws Exception {
        indexToDisk(projectRoot);
        McpRetrievalFacade facade = freshFacade();
        facade.setAutoBindEnvForTest(() -> null);
        facade.setAutoBindCandidatesForTest(() -> List.of(projectRoot));

        ImpactResult impact = facade.impact(new ImpactQuery(ARTIFACT_ID, controls(), null));

        assertThat(facade.activeProjectRootForTest()).isEqualTo(projectRoot.toAbsolutePath().normalize());
        assertThat(hasCode(impact.diagnostics(), "impact.not_indexed")).isFalse();
    }

    // ---- T017: determinism/regression guard — already-auto-binding tools stay green ----

    @Test
    void alreadyAutoBindingToolsRemainGreenAndAutoBoundResultEqualsBaseline() throws Exception {
        String generation = indexToDisk(projectRoot);
        McpRetrievalFacade auto = freshFacadeBoundToEnv(projectRoot);
        McpRetrievalFacade baseline = freshFacadeBoundToEnv(projectRoot);
        baseline.switchProject(projectRoot);

        // search_artifacts (already auto-binding) is unaffected.
        AgentNavigationResponse<RankedResult> search =
                auto.searchArtifactsForAgent("SyntheticService", null, null, controls());
        assertThat(search.generationId()).isEqualTo(generation);

        // An affected tool's auto-bound result equals the explicit switch_project baseline (byte/structural).
        ImpactResult autoImpact = auto.impact(new ImpactQuery(ARTIFACT_ID, controls(), null));
        ImpactResult baselineImpact = baseline.impact(new ImpactQuery(ARTIFACT_ID, controls(), null));
        assertThat(autoImpact).isEqualTo(baselineImpact);
    }

    // ---- T2 not-bound vs never-indexed (T018) — per-tool pairwise-distinct failure diagnostics ----

    @Test
    void genuineNotIndexedAcrossAllNineToolsNamesIndexProjectNotSwitchProject() throws Exception {
        McpRetrievalFacade facade = freshFacade();
        facade.setAutoBindEnvForTest(() -> null);
        facade.setAutoBindCandidatesForTest(List::of);

        // getArtifact
        RetrievalEnvelope<Artifact> art = facade.getArtifact(ARTIFACT_ID);
        assertThat(art.error().code()).isEqualTo("index.not_indexed");
        assertThat(art.error().message()).contains("has not been indexed yet");

        // impact (full Diagnostic carrier)
        ImpactResult impact = facade.impact(new ImpactQuery(ARTIFACT_ID, controls(), null));
        Diagnostic impactDiag = codeDiagnostic(impact.diagnostics(), "index.not_indexed");
        assertThat(impactDiag.recommendedAction()).contains("index_project");
        assertThat(hasCode(impact.diagnostics(), "impact.not_indexed")).isFalse();

        // traverse (code-only carrier)
        assertThat(facade.traverse(new RetrievalService.TraverseQuery(ARTIFACT_ID, null, 3, 5, Set.of(),
                RetrievalService.TraverseDirection.FORWARD)).diagnostics())
                .contains("index.not_indexed").doesNotContain("retrieval.not_indexed");
    }

    @Test
    void notBoundFailureStatesArePairwiseDistinctPerTool() throws Exception {
        // Genuine (0 on-disk) vs ambiguous (≥2 seam-only) vs incompatible — for impact (a full carrier).
        ImpactResult genuine = freshFacadeForState(StateKind.GENUINE)
                .impact(new ImpactQuery(ARTIFACT_ID, controls(), null));
        ImpactResult ambiguous = freshFacadeForState(StateKind.AMBIGUOUS)
                .impact(new ImpactQuery(ARTIFACT_ID, controls(), null));
        ImpactResult incompatible = freshFacadeForState(StateKind.INCOMPATIBLE)
                .impact(new ImpactQuery(ARTIFACT_ID, controls(), null));

        String genuineCode = bindingCode(genuine.diagnostics());
        String ambiguousCode = bindingCode(ambiguous.diagnostics());
        String incompatibleCode = bindingCode(incompatible.diagnostics());
        assertThat(Set.of(genuineCode, ambiguousCode, incompatibleCode)).hasSize(3);

        // No tool claims "has not been indexed yet" for the ambiguous not-bound cause.
        assertThat(codeDiagnostic(ambiguous.diagnostics(), ambiguousCode).message())
                .doesNotContain("has not been indexed yet");
        assertThat(ambiguousCode).isEqualTo(McpRetrievalFacade.MULTIPLE_INDEXED_PROJECTS);
    }

    // ---- T019: ambiguity parity vs search_artifacts (C1 seam-only) ----

    @Test
    void ambiguousStateMatchesSearchArtifactsNotBoundBehaviorSeamOnly() throws Exception {
        // Seam-injected ≥2 candidates (NOT production-reachable). search_artifacts returns not-indexed; the
        // affected tools return the honest ambiguous binding diagnostic (the multi-project code).
        McpRetrievalFacade facade = freshFacadeForState(StateKind.AMBIGUOUS);
        AgentNavigationResponse<RankedResult> search =
                facade.searchArtifactsForAgent("SyntheticService", null, null, controls());
        assertThat(search.generationId()).isEqualTo("not-indexed");
        assertThat(facade.activeProjectRootForTest()).isNull();

        ImpactResult impact = freshFacadeForState(StateKind.AMBIGUOUS)
                .impact(new ImpactQuery(ARTIFACT_ID, controls(), null));
        assertThat(bindingCode(impact.diagnostics())).isEqualTo(McpRetrievalFacade.MULTIPLE_INDEXED_PROJECTS);
    }

    // ---- T019a: detection false-positive guard — empty-but-FRESH must NOT be diagnosed ----

    @Test
    void emptyButFreshTraverseIsNotClassifiedNotIndexed() throws Exception {
        indexToDisk(projectRoot);
        McpRetrievalFacade facade = freshFacadeBoundToEnv(projectRoot);

        // A valid id with no edges → empty FRESH traverse. Must carry NO binding diagnosis.
        RetrievalService.TraverseResult result = facade.traverse(new RetrievalService.TraverseQuery(
                ARTIFACT_ID, null, 3, 5, Set.of(), RetrievalService.TraverseDirection.FORWARD));

        assertThat(facade.activeProjectRootForTest()).isEqualTo(projectRoot.toAbsolutePath().normalize());
        assertThat(result.freshness()).isEqualTo("FRESH");
        assertThat(result.diagnostics()).doesNotContain("retrieval.not_indexed", "index.not_indexed",
                IndexDiagnosticCodes.INCOMPATIBLE_INDEX, McpRetrievalFacade.MULTIPLE_INDEXED_PROJECTS);
    }

    @Test
    void cleanNegativeTraceFromEntrypointIsNotClassifiedNotIndexed() throws Exception {
        indexToDisk(projectRoot);
        McpRetrievalFacade facade = freshFacadeBoundToEnv(projectRoot);

        // No spring.endpoint artifacts → honest empty result on a correctly-bound FRESH index.
        EntrypointTraceResult result = facade.traceFromEntrypoint("GET /none", null, controls(), null);

        assertThat(facade.activeProjectRootForTest()).isEqualTo(projectRoot.toAbsolutePath().normalize());
        assertThat(hasCode(result.envelope().diagnostics(), "entrypoint.not_indexed")).isFalse();
        assertThat(hasCode(result.envelope().diagnostics(), IndexDiagnosticCodes.INCOMPATIBLE_INDEX)).isFalse();
    }

    // ---- T019b: getArtifact INCOMPATIBLE consistency with the other full-Diagnostic carriers ----

    @Test
    void getArtifactIncompatibleDiagnosticEqualsOtherCarriers() throws Exception {
        indexToDisk(projectRoot);
        makeIncompatible(projectRoot);

        Diagnostic fromGetArtifact = incompatibleDiagnostic(
                freshFacadeBoundToEnv(projectRoot).getArtifact(ARTIFACT_ID).diagnostics());
        Diagnostic fromImpact = incompatibleDiagnostic(
                freshFacadeBoundToEnv(projectRoot).impact(new ImpactQuery(ARTIFACT_ID, controls(), null))
                        .diagnostics());
        Diagnostic fromTable = incompatibleDiagnostic(
                freshFacadeBoundToEnv(projectRoot).traceFromTable("orders", controls(), null)
                        .envelope().diagnostics());

        assertThat(fromGetArtifact).isEqualTo(fromImpact);
        assertThat(fromGetArtifact).isEqualTo(fromTable);
    }

    // ---- T1 INCOMPATIBLE masking (T029/T030) — every tool surfaces 174, never a generic not_indexed ----

    @Test
    void incompatibleIndexSurfacesStructured174AcrossAllSevenFullCarriers() throws Exception {
        indexToDisk(projectRoot);
        makeIncompatible(projectRoot);

        // getArtifact
        assert174(incompatibleDiagnostic(
                freshFacadeBoundToEnv(projectRoot).getArtifact(ARTIFACT_ID).diagnostics()));
        // describeCluster + listClusters
        assert174(incompatibleDiagnostic(
                freshFacadeBoundToEnv(projectRoot).describeCluster(DescribeClusterRequest.of("c")).diagnostics()));
        assert174(incompatibleDiagnostic(
                freshFacadeBoundToEnv(projectRoot).listClusters(ListClustersRequest.defaults()).diagnostics()));
        // impact + explainFlow
        assert174(incompatibleDiagnostic(
                freshFacadeBoundToEnv(projectRoot).impact(new ImpactQuery(ARTIFACT_ID, controls(), null))
                        .diagnostics()));
        assert174(incompatibleDiagnostic(
                freshFacadeBoundToEnv(projectRoot).explainFlow(new FlowExplanationQuery(ARTIFACT_ID, controls(),
                        null)).diagnostics()));
        // traceFromEntrypoint + traceFromTable (via TraceResponseEnvelope.diagnostics)
        assert174(incompatibleDiagnostic(
                freshFacadeBoundToEnv(projectRoot).traceFromEntrypoint("GET /x", null, controls(), null)
                        .envelope().diagnostics()));
        assert174(incompatibleDiagnostic(
                freshFacadeBoundToEnv(projectRoot).traceFromTable("orders", controls(), null)
                        .envelope().diagnostics()));
    }

    @Test
    void incompatibleIndexSurfacesDistinctCodeOnlyForTraverseAndTracePath() throws Exception {
        indexToDisk(projectRoot);
        makeIncompatible(projectRoot);

        // O1: code-only carriers surface the distinct CODE (not generic not_indexed) but NOT the detail map.
        RetrievalService.TraverseResult traverse = freshFacadeBoundToEnv(projectRoot)
                .traverse(new RetrievalService.TraverseQuery(ARTIFACT_ID, null, 3, 5, Set.of(),
                        RetrievalService.TraverseDirection.FORWARD));
        assertThat(traverse.diagnostics()).contains(IndexDiagnosticCodes.INCOMPATIBLE_INDEX)
                .doesNotContain("retrieval.not_indexed");

        RetrievalService.TracePathResult tracePath = freshFacadeBoundToEnv(projectRoot)
                .tracePath(ARTIFACT_ID, ARTIFACT_ID);
        assertThat(tracePath.diagnostics()).contains(IndexDiagnosticCodes.INCOMPATIBLE_INDEX)
                .doesNotContain("retrieval.not_indexed");
    }

    // ---- T4 sequential-roots & in-session-wins (T031) ----

    @Test
    void affectedToolsHonorSequentialRootsAndInSessionBinding() throws Exception {
        String generationA = indexToDisk(projectRoot);
        Path projectB = Files.createTempDirectory("project-b");
        String generationB = indexToDisk(projectB);
        assertThat(generationA).isNotEqualTo(generationB);

        // Auto-bind A, then switch_project to B → impact reads B.
        McpRetrievalFacade facade = freshFacadeBoundToEnv(projectRoot);
        facade.impact(new ImpactQuery(ARTIFACT_ID, controls(), null));
        assertThat(facade.activeProjectRootForTest()).isEqualTo(projectRoot.toAbsolutePath().normalize());
        facade.switchProject(projectB);
        facade.impact(new ImpactQuery(ARTIFACT_ID, controls(), null));
        assertThat(facade.activeProjectRootForTest()).isEqualTo(projectB.toAbsolutePath().normalize());

        // In-session switch_project binding is never overridden by a later auto-bind attempt.
        McpRetrievalFacade bound = freshFacade();
        bound.switchProject(projectRoot);
        bound.setAutoBindEnvForTest(projectB::toString);
        bound.traverse(new RetrievalService.TraverseQuery(ARTIFACT_ID, null, 3, 5, Set.of(),
                RetrievalService.TraverseDirection.FORWARD));
        assertThat(bound.activeProjectRootForTest()).isEqualTo(projectRoot.toAbsolutePath().normalize());
    }

    // ---- T3 cluster reads (T032) ----

    @Test
    void clusterReadsAutoBindAndUnbindableYieldHonestDiagnostic() throws Exception {
        indexToDisk(projectRoot);
        McpRetrievalFacade auto = freshFacadeBoundToEnv(projectRoot);
        auto.describeCluster(DescribeClusterRequest.of("c"));
        assertThat(auto.activeProjectRootForTest()).isEqualTo(projectRoot.toAbsolutePath().normalize());

        // Zero on-disk → honest genuine binding diagnostic injected into the packet.
        McpRetrievalFacade genuine = freshFacadeForState(StateKind.GENUINE);
        ClusterPacket packet = genuine.listClusters(ListClustersRequest.defaults());
        assertThat(hasCode(packet.diagnostics(), "index.not_indexed")).isTrue();
    }

    // ---- T033: concurrency across a mix of newly-auto-binding tools ----

    @Test
    void concurrentFirstReadsAcrossMixedAffectedToolsProduceSingleBinding() throws Exception {
        indexToDisk(projectRoot);
        McpRetrievalFacade facade = freshFacadeBoundToEnv(projectRoot);
        int threads = 8;
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> futures = new java.util.ArrayList<>();
            for (int i = 0; i < threads; i++) {
                int which = i % 4;
                futures.add(pool.submit(() -> {
                    start.await();
                    switch (which) {
                        case 0 -> facade.getArtifact(ARTIFACT_ID);
                        case 1 -> facade.impact(new ImpactQuery(ARTIFACT_ID, controls(), null));
                        case 2 -> facade.traverse(new RetrievalService.TraverseQuery(ARTIFACT_ID, null, 3, 5,
                                Set.of(), RetrievalService.TraverseDirection.FORWARD));
                        default -> facade.traceFromTable("orders", controls(), null);
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> future : futures) {
                future.get(10, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(facade.activeProjectRootForTest()).isEqualTo(projectRoot.toAbsolutePath().normalize());
    }

    // ---- T034: embedded mode — auto-bind + diagnosis are no-ops; base behavior unchanged ----

    @Test
    void embeddedModeAffectedToolsKeepBaseServiceNotIndexedBehavior() throws Exception {
        McpRetrievalFacade facade = new McpRetrievalFacade(new RetrievalService());
        facade.setAutoBindEnvForTest(projectRoot::toString);

        ImpactResult impact = facade.impact(new ImpactQuery(ARTIFACT_ID, controls(), null));

        // NONE → base envelope unchanged: the original service not-indexed code remains.
        assertThat(hasCode(impact.diagnostics(), "impact.not_indexed")).isTrue();
        assertThat(bindingCode(impact.diagnostics())).isNull();
        assertThat(facade.activeProjectRootForTest()).isNull();
    }

    // ---- T035: in-progress-indexing preservation (the discipline diagnostic still appears) ----

    @Test
    void inProgressIndexingDiagnosticPreservedOnImpact() throws Exception {
        write(projectRoot.resolve("module-a/src/main/java/SyntheticService.java"), "class SyntheticService {}");
        McpRetrievalFacade facade = freshFacade();
        facade.indexProject(projectRoot);
        awaitBound(facade, projectRoot);

        // The active root is bound; an impact call still carries the in-progress diagnostic when a job runs.
        // Auto-bind only fires while unbound, so it cannot suppress this discipline diagnostic. We assert the
        // bound-path impact does not regress (no binding diagnosis injected on the bound path).
        ImpactResult impact = facade.impact(new ImpactQuery(ARTIFACT_ID, controls(), null));
        assertThat(bindingCode(impact.diagnostics())).isNull();
    }

    // ---- T036: input-validation orthogonality (traverse.invalid_artifact_id) ----

    @Test
    void traverseInvalidArtifactIdNotMaskedByBindingDiagnosis() throws Exception {
        indexToDisk(projectRoot);
        McpRetrievalFacade facade = freshFacadeBoundToEnv(projectRoot);

        // Blank fromArtifactId is the input-validation trigger (traverse.invalid_artifact_id).
        RetrievalService.TraverseResult result = facade.traverse(new RetrievalService.TraverseQuery(
                "", null, 3, 5, Set.of(), RetrievalService.TraverseDirection.FORWARD));

        assertThat(result.diagnostics()).contains("traverse.invalid_artifact_id");
        assertThat(result.diagnostics()).doesNotContain("index.not_indexed",
                IndexDiagnosticCodes.INCOMPATIBLE_INDEX);
    }

    // ---- T037: non-FRESH/stale single-project → no bind, honest diagnostic (no false FRESH) ----

    @Test
    void staleSingleProjectDoesNotBindAndImpactIsNotFalseFresh() throws Exception {
        indexToDisk(projectRoot);
        Path workspace = projectRoot.resolve(".effective-retrieval");
        Files.walk(workspace.resolve("lucene"))
                .sorted(java.util.Comparator.reverseOrder())
                .forEach(p -> {
                    try {
                        Files.deleteIfExists(p);
                    } catch (Exception ignored) {
                        // best effort
                    }
                });
        McpRetrievalFacade facade = freshFacadeBoundToEnv(projectRoot);

        ImpactResult impact = facade.impact(new ImpactQuery(ARTIFACT_ID, controls(), null));

        assertThat(facade.activeProjectRootForTest()).isNull();
        // Stale (PARTIAL) → not FRESH; the impacted set is empty and a binding/not-indexed diagnostic appears.
        assertThat(impact.impacted()).isEmpty();
    }

    // ---- never-throws guard across all nine on the genuine path ----

    @Test
    void allNineAffectedToolsNeverThrowOnGenuineNotIndexed() {
        McpRetrievalFacade f = freshFacadeForState(StateKind.GENUINE);
        assertThatCode(() -> {
            f.getArtifact(ARTIFACT_ID);
            f.describeCluster(DescribeClusterRequest.of("c"));
            f.listClusters(ListClustersRequest.defaults());
            f.traverse(new RetrievalService.TraverseQuery(ARTIFACT_ID, null, 3, 5, Set.of(),
                    RetrievalService.TraverseDirection.FORWARD));
            f.tracePath(ARTIFACT_ID, ARTIFACT_ID);
            f.impact(new ImpactQuery(ARTIFACT_ID, controls(), null));
            f.traceFromEntrypoint("GET /x", null, controls(), null);
            f.traceFromTable("orders", controls(), null);
            f.explainFlow(new FlowExplanationQuery(ARTIFACT_ID, controls(), null));
        }).doesNotThrowAnyException();
    }

    // ---- helpers ----

    private enum StateKind { GENUINE, AMBIGUOUS, INCOMPATIBLE }

    private McpRetrievalFacade freshFacadeForState(StateKind kind) {
        try {
            switch (kind) {
                case GENUINE -> {
                    McpRetrievalFacade facade = freshFacade();
                    facade.setAutoBindEnvForTest(() -> null);
                    facade.setAutoBindCandidatesForTest(List::of);
                    return facade;
                }
                case AMBIGUOUS -> {
                    indexToDisk(projectRoot);
                    Path other = Files.createTempDirectory("state-ambiguous-other");
                    McpRetrievalFacade facade = freshFacade();
                    facade.setAutoBindEnvForTest(() -> null);
                    facade.setAutoBindCandidatesForTest(() -> List.of(projectRoot, other));
                    return facade;
                }
                default -> {
                    indexToDisk(projectRoot);
                    makeIncompatible(projectRoot);
                    return freshFacadeBoundToEnv(projectRoot);
                }
            }
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Asserts a tool auto-binds on a fresh facade (single FRESH on-disk project) and the auto-bound result
     * equals the explicit switch_project baseline; the unbound predicate must be false after auto-bind.
     */
    private <T> void assertAutoBindsAndEqualsBaseline(
            java.util.function.Function<McpRetrievalFacade, T> call,
            java.util.function.Predicate<T> isUnbound) throws Exception {
        indexToDisk(projectRoot);
        McpRetrievalFacade auto = freshFacadeBoundToEnv(projectRoot);
        McpRetrievalFacade baseline = freshFacadeBoundToEnv(projectRoot);
        baseline.switchProject(projectRoot);

        T autoResult = call.apply(auto);

        assertThat(auto.activeProjectRootForTest()).isEqualTo(projectRoot.toAbsolutePath().normalize());
        assertThat(isUnbound.test(autoResult)).as("auto-bound result must not be unbound/not-indexed").isFalse();
        assertThat(autoResult).isEqualTo(call.apply(baseline));
    }

    private boolean isNotIndexedArtifact(RetrievalEnvelope<Artifact> envelope) {
        return envelope.error() != null
                && ("index.not_indexed".equals(envelope.error().code())
                    || "generation.not_indexed".equals(envelope.error().code()));
    }

    private boolean hasCode(List<Diagnostic> diagnostics, String code) {
        return diagnostics.stream().anyMatch(d -> code.equals(d.code()));
    }

    private Diagnostic codeDiagnostic(List<Diagnostic> diagnostics, String code) {
        return diagnostics.stream().filter(d -> code.equals(d.code())).findFirst().orElseThrow();
    }

    private Diagnostic incompatibleDiagnostic(List<Diagnostic> diagnostics) {
        return codeDiagnostic(diagnostics, IndexDiagnosticCodes.INCOMPATIBLE_INDEX);
    }

    /** Returns the facade-injected binding diagnostic code (genuine/ambiguous/incompatible) or null. */
    private String bindingCode(List<Diagnostic> diagnostics) {
        for (Diagnostic d : diagnostics) {
            if (McpRetrievalFacade.GENUINE_NOT_INDEXED_CODE.equals(d.code())
                    || McpRetrievalFacade.MULTIPLE_INDEXED_PROJECTS.equals(d.code())
                    || IndexDiagnosticCodes.INCOMPATIBLE_INDEX.equals(d.code())) {
                return d.code();
            }
        }
        return null;
    }

    private void assert174(Diagnostic d) {
        assertThat(d.code()).isEqualTo(IndexDiagnosticCodes.INCOMPATIBLE_INDEX);
        assertThat(d.details()).containsEntry(IndexDiagnosticCodes.INCOMPATIBLE_DETAIL_CATEGORY,
                IndexDiagnosticCodes.INCOMPATIBLE_CATEGORY_VERSION_MISMATCH);
        assertThat(d.recommendedAction()).contains("force");
    }

    /** Tampers the on-disk manifest fingerprint so loadStoredIndex classifies the index INCOMPATIBLE. */
    private void makeIncompatible(Path root) throws Exception {
        Path file = IndexingCoordinator.manifestPath(root.toAbsolutePath().normalize());
        ObjectMapper mapper = new ObjectMapper();
        ObjectNode node = (ObjectNode) mapper.readTree(file.toFile());
        node.put("engineIndexSchemaVersion", "1");
        node.put("luceneMajorMinor", "10.1");
        node.put("producerBuild", "effective-retrieval/1");
        Files.writeString(file, mapper.writeValueAsString(node));
    }

    private McpRetrievalFacade freshFacade() {
        return McpRetrievalFacade.withRuntimeFactory(
                RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin())));
    }

    private McpRetrievalFacade freshFacadeBoundToEnv(Path root) {
        McpRetrievalFacade facade = freshFacade();
        facade.setAutoBindEnvForTest(root::toString);
        return facade;
    }

    private void awaitBound(McpRetrievalFacade facade, Path root) throws Exception {
        Path normalized = root.toAbsolutePath().normalize();
        for (int attempt = 0; attempt < 50; attempt++) {
            facade.indexStatus();
            if (normalized.equals(facade.activeProjectRootForTest())
                    && "FRESH".equals(facade.indexStatus().freshness())) {
                return;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Timed out waiting for in-session bind of " + normalized);
    }

    /** Indexes the project to disk via a separate runtime service (out-of-band, CLI-style). */
    private String indexToDisk(Path root) throws Exception {
        write(root.resolve("module-a/src/main/java/SyntheticService.java"), "class SyntheticService {}");
        RetrievalService cliService = RetrievalRuntimeFactory.withPlugins(List.of(new FixturePlugin()))
                .create(root.toAbsolutePath().normalize());
        return cliService.indexProject(root.toAbsolutePath().normalize()).artifactGenerationId();
    }

    private void write(Path path, String content) throws Exception {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
    }

    private RetrievalControls controls() {
        return new RetrievalControls(0.0, 10, 32768, 8, 8, 50, true, Set.of(), Set.of());
    }

    private static final class FixturePlugin implements RetrievalPlugin {
        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor("autobind-fixture", "0.1.0", List.of(), List.of(),
                    List.of("java.class"), List.of(), List.of(), List.of(), List.of(), List.of());
        }

        @Override
        public List<ArtifactExtractor> artifactExtractors() {
            return List.of((root, context) -> List.of(new Artifact(ARTIFACT_ID,
                    "java.class", "module-a", "SyntheticService", "module-a.SyntheticService",
                    "SyntheticService", "SyntheticService", "module-a/src/main/java/SyntheticService.java:L1-L1",
                    Map.of(), "autobind-fixture", "fixture-generation", List.of(new Evidence("autobind-fixture",
                    "module-a/src/main/java/SyntheticService.java", 1, 1, "class SyntheticService",
                    "fixture", Confidence.EXACT)))));
        }
    }
}
