package io.effective.retrieval.tests.output;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolOutcome;
import io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolRequest;
import io.effective.retrieval.core.runtime.service.resolve.ResolvedRef;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 407 (FR-014, TQ-003) — the advisory and its per-row twin move together on the SERVED page.
 *
 * <p>Feature 093 derives {@code rankExplanation.bm25FalsePositiveRisk} from the page-level code, never
 * recomputing it, and emits it on every BM25 row as a boolean. So when the subject-seed resolver
 * withholds the code, every row's flag must read {@code false} in the same case, beside {@code subject_seed.applied} — and stay beside {@code subject_seed.no_subject}
 * when nothing resolved. The read-model half is {@code Bm25FalsePositiveRiskResolverTest}; this is the
 * same fixture rendered through {@code SearchArtifactsTool.toPayload(..., FULL, true)}.
 */
class Bm25AdvisoryRankExplanationTest {

    private static final String GEN = "gen-407-tq003";
    private static final String RISK = "retrieval.bm25_false_positive_risk";

    @TempDir
    Path projectRoot;

    @Test
    void aResolvedSubjectWithholdsTheCodeAndEveryRowsFlag() {
        Map<String, Object> page = rendered(true);

        assertThat(diagnostics(page)).doesNotContain(RISK).contains(SearchDiagnosticCodes.SUBJECT_SEED_APPLIED);
        for (Map<String, Object> explanation : explanations(page)) {
            assertThat(explanation).as("a BM25 row on a page whose code was withheld")
                    .containsEntry("matchTier", "BM25").containsEntry("bm25FalsePositiveRisk", false);
        }
    }

    @Test
    void anUnresolvedSubjectKeepsTheCodeAndEveryRowsFlag() {
        Map<String, Object> page = rendered(false);

        assertThat(diagnostics(page)).contains(RISK, SearchDiagnosticCodes.SUBJECT_SEED_NO_SUBJECT);
        for (Map<String, Object> explanation : explanations(page)) {
            assertThat(explanation).containsEntry("matchTier", "BM25").containsEntry("bm25FalsePositiveRisk", true);
        }
    }

    // ------------------------------------------------------------------ fixture

    private Map<String, Object> rendered(boolean resolves) {
        RetrievalControls controls = new RetrievalControls(0.0, 50, 1 << 20, 8, 8, 200, true, Set.of(), Set.of())
                .withIncludeFuzzyMatches(true)
                .withSubjectSeed(true);
        AgentNavigationResponse<RankedResult> response =
                service(resolves).searchArtifactsForAgent("Zephyr", null, null, controls);
        assertThat(response.data()).as("the fixture serves rows").isNotEmpty();
        assertThat(response.data()).extracting(RankedResult::matchPhase).containsOnly(MatchPhase.BM25);
        return SearchArtifactsTool.toPayload(response, DetailLevel.FULL, true);
    }

    @SuppressWarnings("unchecked")
    private static List<String> diagnostics(Map<String, Object> page) {
        return (List<String>) page.get("diagnostics");
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> explanations(Map<String, Object> page) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> row : (List<Map<String, Object>>) page.get("data")) {
            out.add((Map<String, Object>) row.get("rankExplanation"));
        }
        assertThat(out).as("every row carries a rankExplanation").doesNotContainNull().isNotEmpty();
        return out;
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
