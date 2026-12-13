package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.IndexRemediation;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.core.runtime.workflow.RecoveryHintBuilder;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 317 US3 (FR-003/FR-010) — an empty {@code search_artifacts} on an unusable index says so,
 * instead of returning {@code retrieval.no_results} and letting an agent read a configuration
 * problem as an absence of code.
 *
 * <p>Two things are pinned that are easy to get backwards. First, the code is the <b>existing</b>
 * {@code retrieval.not_indexed} that {@code tracePath} and {@code traverse} already emit — minting a
 * second not-indexed code would create exactly the duplicate vocabulary FR-003 exists to prevent.
 * Second, this is a <b>gate</b>, not a ranking: on an unusable index a request-side explanation is
 * not merely lower-priority, it is false.
 */
class SearchArtifactsNotIndexedDiagnosticTest {

    @TempDir
    Path projectRoot;

    private static final String NOT_INDEXED = "retrieval.not_indexed";

    // --- the gate fires ------------------------------------------------------------------------

    @Test
    void anUnwiredServiceReportsNotIndexedRatherThanNoResults() {
        RetrievalService service = new RetrievalService();

        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent("PatientService", null, null, RetrievalControls.defaults(), null);

        assertThat(response.data()).isEmpty();
        assertThat(response.diagnostics()).contains(NOT_INDEXED);
        assertThat(response.diagnostics())
                .as("a configuration problem must not be reported as an absence of code")
                .doesNotContain("retrieval.no_results");
    }

    @Test
    void theNotIndexedGateOutranksTheOverConstrainedExplanation() {
        // With a kind filter present, the pre-317 code would have returned over_constrained — a
        // request-side explanation that is FALSE when there is no corpus to constrain.
        RetrievalService service = new RetrievalService();

        AgentNavigationResponse<RankedResult> response =
                service.searchArtifactsForAgent("PatientService", "java.class", null, RetrievalControls.defaults(), null);

        assertThat(response.diagnostics()).contains(NOT_INDEXED);
        assertThat(response.diagnostics()).doesNotContain("retrieval.over_constrained");
    }

    @Test
    void theNotIndexedResultCarriesTheRemediationAndItMatchesResolvesWordExactly() {
        // FR-007: the code alone is half an answer. The agent must also receive the command, and it
        // must be the SAME command resolve_symbol renders for the same condition.
        RetrievalService service = new RetrievalService();

        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                "PatientService", null, null, RetrievalControls.defaults(), null);

        assertThat(response.diagnostics()).contains(NOT_INDEXED);
        assertThat(response.refinementHints())
                .as("the not-indexed code must travel with its remediation")
                .anySatisfy(hint -> {
                    assertThat(hint.reason()).isEqualTo(NOT_INDEXED);
                    assertThat(hint.expectedEffect())
                            .isEqualTo(new RecoveryHintBuilder().indexProject().reason());
                    assertThat(hint.expectedEffect()).contains(IndexRemediation.INDEX);
                });
    }

    @Test
    void aUsableIndexNeverCarriesTheNotIndexedRemediationHint() {
        RetrievalService service = indexedService();

        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                "nothingmatchesthisxyzzy", null, null, RetrievalControls.defaults(), null);

        assertThat(response.refinementHints())
                .as("hint present IFF code present — the structure feature 257 established")
                .noneSatisfy(hint -> assertThat(hint.reason()).isEqualTo(NOT_INDEXED));
    }

    @Test
    void theReusedCodeIsTheExistingOneAndNoSearchLocalVariantIsMinted() {
        RetrievalService service = new RetrievalService();

        List<String> diagnostics = service.searchArtifactsForAgent("x", null, null, RetrievalControls.defaults(), null).diagnostics();

        assertThat(diagnostics).contains(NOT_INDEXED);
        assertThat(diagnostics).noneMatch(code -> code.equals("search.not_indexed"));
        assertThat(diagnostics).noneMatch(code -> code.equals("index.not_indexed"));
    }

    // --- the gate does NOT fire on a usable index ----------------------------------------------

    @Test
    void aUsableIndexWithNoMatchKeepsTheHonestNoResults() {
        RetrievalService service = indexedService();

        AgentNavigationResponse<RankedResult> response =
                service.searchArtifactsForAgent("nothingmatchesthisxyzzy", null, null, RetrievalControls.defaults(), null);

        assertThat(response.data()).isEmpty();
        assertThat(response.diagnostics())
                .as("a READY index that simply has no match is an honest empty, not a scope problem")
                .doesNotContain(NOT_INDEXED);
    }

    @Test
    void aUsableIndexWithAnOverConstrainedQueryKeepsItsRequestSideCode() {
        RetrievalService service = indexedService();

        AgentNavigationResponse<RankedResult> response =
                service.searchArtifactsForAgent("nothingmatchesthisxyzzy", "java.class", null, RetrievalControls.defaults(), null);

        assertThat(response.diagnostics()).doesNotContain(NOT_INDEXED);
        assertThat(response.diagnostics()).contains("retrieval.over_constrained");
    }

    @Test
    void aLiveCorpusWhoseFreshnessFieldStillReadsNotIndexedDoesNotTriggerTheGate() {
        // The defect a shipped test caught during implementation: the `freshness` field defaults to
        // "NOT_INDEXED" and tracks the manifest-backed generation, NOT whether anything is
        // searchable. A service can hold a full Lucene index while that field is untouched. Gating
        // on the field produced a false "not indexed" for a corpus that was demonstrably there —
        // this feature's own mis-direction, pointed the other way. The gate keys on corpus presence.
        List<Artifact> artifacts = List.of(artifact());
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(artifacts, "gen-1");
        RetrievalService service = new RetrievalService(null, lucene, new GraphTraversalService(),
                new GraphSnapshotStore(), new IndexingManifestStore(), projectRoot);

        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                "nothingmatchesthisxyzzy", "java.class", "orders", RetrievalControls.defaults(), null);

        assertThat(response.data()).isEmpty();
        assertThat(response.diagnostics()).containsExactly("retrieval.over_constrained");
        assertThat(response.diagnostics()).doesNotContain(NOT_INDEXED);
    }

    @Test
    void anInMemoryCorpusWithNoLuceneIndexIsUsableAndDoesNotTriggerTheGate() {
        // The second over-fire this predicate produced, caught by the shipped
        // PathFilterExcludedAllDiagnosticTest suite: RetrievalService answers from an in-memory
        // artifact list when no Lucene index is present, so requiring Lucene reported "not indexed"
        // for a corpus that could answer and swallowed every request-side explanation.
        RetrievalService service = new RetrievalService();
        service.addArtifacts(List.of(artifact()));
        service = service.withFreshness("CURRENT");

        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                "nothingmatchesthisxyzzy", "java.class", null, RetrievalControls.defaults(), null);

        assertThat(response.data()).isEmpty();
        assertThat(response.diagnostics()).doesNotContain(NOT_INDEXED);
        assertThat(response.diagnostics()).contains("retrieval.over_constrained");
    }

    @Test
    void aSuccessfulSearchIsUnaffected() {
        RetrievalService service = indexedService();

        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent("PatientService", null, null, RetrievalControls.defaults(), null);

        assertThat(response.data()).isNotEmpty();
        assertThat(response.diagnostics()).doesNotContain(NOT_INDEXED);
    }

    private RetrievalService indexedService() {
        List<Artifact> artifacts = List.of(artifact());
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, "gen-1");
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build("gen-1", "gen-1", artifacts, List.of()));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest("gen-1", artifacts.size(), Map.of(), List.of(), List.of(),
                        "2026-05-27T00:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(),
                graphStore, manifestStore, projectRoot).withFreshness("CURRENT");
    }

    private static Artifact artifact() {
        Evidence evidence = new Evidence("p", "PatientService.java", 1, 1, "PatientService", "x",
                Confidence.EXACT);
        return new Artifact("java.class:org.openmrs.PatientService", "java.class", "root",
                "PatientService", "org.openmrs.PatientService", "PatientService",
                "PatientService class", "PatientService.java:L1", Map.of(), "p", "gen-1",
                List.of(evidence));
    }
}
