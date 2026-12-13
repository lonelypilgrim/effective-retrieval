package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolOutcome;
import io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolRequest;
import io.effective.retrieval.core.runtime.service.resolve.ResolvedRef;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 407 (FR-014, US3, T032): {@code retrieval.bm25_false_positive_risk} is conditional on the
 * subject-seed resolver's outcome. Driven through the REAL read model (real Lucene, on-disk snapshot);
 * only {@code resolveSymbolForSearch} (the search-side resolve) is stubbed, so the resolver's verdict is the
 * one variable.
 *
 * <p>Every page here is BM25-only (asserted), which is the page the advisory exists for. Before 407
 * it fired on all of them; the conjunct withholds it exactly when the resolver ran AND resolved a
 * subject — the case the slice-013 census showed it misfiring on.
 */
class Bm25FalsePositiveRiskResolverTest {

    private static final String GEN = "gen-407";
    private static final String RISK = "retrieval.bm25_false_positive_risk";
    private static final String BROAD = "retrieval.broad_query";

    @TempDir
    Path projectRoot;

    @Test
    void aResolvedSubjectWithholdsTheAdvisory() {
        AgentNavigationResponse<RankedResult> page = search("Zephyr", true, true, 50);
        assertBm25Only(page);
        assertThat(page.diagnostics()).doesNotContain(RISK).contains(SearchDiagnosticCodes.SUBJECT_SEED_APPLIED);
    }

    @Test
    void anUnresolvedSubjectKeepsTheAdvisoryBesideNoSubject() {
        AgentNavigationResponse<RankedResult> page = search("Zephyr", true, false, 50);
        assertBm25Only(page);
        assertThat(page.diagnostics()).contains(RISK, SearchDiagnosticCodes.SUBJECT_SEED_NO_SUBJECT);
    }

    @Test
    void withTheResolverOffTheRuleIsUnchanged() {
        // The stub WOULD resolve; subjectSeed=false means the resolver never runs, so its verdict
        // must not be consulted — this is the pre-407 rule, byte for byte.
        AgentNavigationResponse<RankedResult> page = search("Zephyr", false, true, 50);
        assertBm25Only(page);
        assertThat(page.diagnostics()).contains(RISK)
                .doesNotContain(SearchDiagnosticCodes.SUBJECT_SEED_APPLIED, SearchDiagnosticCodes.SUBJECT_SEED_NO_SUBJECT);
    }

    @Test
    void aQueryWithNoSubjectShapedTokenResolvesNothingAndKeepsTheAdvisory() {
        // All lower-case: the resolver runs and skips every token silently (no subject-shaped token),
        // so hasSubjects() is false and the page is the advisory's page.
        AgentNavigationResponse<RankedResult> page = search("zephyr", true, true, 50);
        assertBm25Only(page);
        assertThat(page.diagnostics()).contains(RISK);
    }

    @Test
    void aShortResolvingQueryThatFillsThePageFallsThroughToBroadQuery() {
        // The conjunct withholds the advisory; the decision then falls through to the branch an
        // identity-anchored page reaches: a <= 2-character query that fills the page is broad.
        AgentNavigationResponse<RankedResult> page = search("Ze", true, true, 3);
        assertBm25Only(page);
        assertThat(page.data()).hasSize(3);
        assertThat(page.diagnostics()).doesNotContain(RISK).contains(BROAD);

        AgentNavigationResponse<RankedResult> unresolved = search("Ze", true, false, 3);
        assertThat(unresolved.diagnostics()).as("the same page with no subject is the advisory's")
                .contains(RISK).doesNotContain(BROAD);
    }

    // ------------------------------------------------------------------ fixture

    private AgentNavigationResponse<RankedResult> search(String query, boolean subjectSeed, boolean resolves,
            int maxResults) {
        RetrievalControls controls = new RetrievalControls(0.0, maxResults, 1 << 20, 8, 8, 200, true,
                Set.of(), Set.of())
                .withIncludeFuzzyMatches(true)
                .withSubjectSeed(subjectSeed);
        return service(resolves).searchArtifactsForAgent(query, null, null, controls);
    }

    private static void assertBm25Only(AgentNavigationResponse<RankedResult> page) {
        assertThat(page.data()).as("the fixture must serve rows").isNotEmpty();
        assertThat(page.data()).extracting(RankedResult::matchPhase)
                .as("a BM25-only page is the advisory's precondition; otherwise these cases prove nothing")
                .containsOnly(MatchPhase.BM25);
    }

    private RetrievalService service(boolean resolves) {
        List<Artifact> artifacts = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            String id = "java.class:WindTurbine" + i;
            artifacts.add(new Artifact(id, "java.class", "root", "WindTurbine" + i, "com.example.WindTurbine" + i,
                    "summary", "zephyr ze breeze rotor " + i, "src/WindTurbine" + i + ".java", Map.of(), "test", GEN,
                    List.of(new Evidence("test", "src/WindTurbine" + i + ".java", 1, 1, id, "fixture",
                            Confidence.EXACT))));
        }
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, GEN);
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build(GEN, GEN, artifacts, List.of()));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest(GEN, artifacts.size(), Map.of(), List.of(), List.of(), "2026-11-09T00:00:00Z"));
        return new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore, projectRoot) {
            @Override
            protected ResolveSymbolOutcome resolveSymbolForSearch(ResolveSymbolRequest request) {
                if (!resolves) {
                    return ResolveSymbolOutcome.none(GEN, GenerationFreshnessState.CURRENT, List.of());
                }
                return ResolveSymbolOutcome.unique(new ResolvedRef("java.class:WindTurbine0", "java.class",
                        "WindTurbine0", "com.example.WindTurbine0", Confidence.EXACT, List.of(),
                        "src/WindTurbine0.java", 1), GEN, GenerationFreshnessState.CURRENT, List.of());
            }
        };
    }
}
