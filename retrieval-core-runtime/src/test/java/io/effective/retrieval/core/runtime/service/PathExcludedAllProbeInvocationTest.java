package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.QueryFilters;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import io.effective.retrieval.core.api.model.TestScope;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 226 (AC7 cost guarantee, T010(b)): proves the path-exclusion probe issues NO second
 * candidate query on the results-returned hot path.
 *
 * <p>Seam: {@link RetrievalService} routes every candidate search through
 * {@link LuceneArtifactSearch#searchCandidates} when an index is present. A counting subclass
 * instruments that single seam, so the count of candidate searches per request is observable
 * EXACTLY. The probe in {@link RetrievalService#pathExcludedAllProbe} runs a SECOND
 * {@code searchCandidates} (pathFilter stripped) only when the primary page is empty — so:
 * <ul>
 *   <li>results-returned path ⇒ exactly ONE candidate search (probe NOT invoked), and</li>
 *   <li>path-excluded-all trigger path ⇒ exactly TWO (primary + probe), confirming the counter is a
 *       faithful probe detector and the single-call assertion is meaningful, not vacuous.</li>
 * </ul>
 */
class PathExcludedAllProbeInvocationTest {

    @TempDir
    Path projectRoot;

    /** A {@link LuceneArtifactSearch} that counts {@link #searchCandidates} invocations. */
    private static final class CountingLuceneArtifactSearch extends LuceneArtifactSearch {
        final AtomicInteger candidateSearches = new AtomicInteger();

        @Override
        public synchronized List<RankedResult> searchCandidates(
                String query, String kindFilter, String moduleFilter, RetrievalControls controls) {
            candidateSearches.incrementAndGet();
            return super.searchCandidates(query, kindFilter, moduleFilter, controls);
        }
    }

    @Test
    void resultsReturnedHotPathIssuesExactlyOneCandidateSearchAndNoProbe() {
        CountingLuceneArtifactSearch lucene = new CountingLuceneArtifactSearch();
        RetrievalService service = indexed(lucene, List.of(
                method("java.method:com.acme.api.OrderService#placeOrder()", "placeOrder",
                        "placeOrder order service", "src/main/java/com/acme/api/OrderService.java")));

        // pathFilter RETAINS the matched artifact ⇒ ranked non-empty ⇒ probe must not run.
        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                "placeOrder", null, null, controls(pathFilter(Set.of("src/main/**"))), null);

        assertThat(response.data()).extracting(RankedResult::artifactId)
                .containsExactly("java.method:com.acme.api.OrderService#placeOrder()");
        assertThat(response.diagnostics()).doesNotContain(SearchDiagnosticCodes.PATH_EXCLUDED_ALL);
        // EXACTLY one candidate search: the primary. The probe issued NO second query (AC7).
        assertThat(lucene.candidateSearches.get())
                .as("results-returned hot path must issue exactly one candidate search (no probe)")
                .isEqualTo(1);
    }

    @Test
    void pathExcludedAllTriggerPathIssuesExactlyTwoCandidateSearches() {
        // Control: prove the counter actually observes the probe — when the page is empty due to the
        // pathFilter, the probe DOES run, so the count is EXACTLY two (primary + pathFilter-stripped
        // probe). This makes the single-call assertion above non-vacuous.
        CountingLuceneArtifactSearch lucene = new CountingLuceneArtifactSearch();
        RetrievalService service = indexed(lucene, List.of(
                method("java.method:com.acme.api.OrderService#placeOrder()", "placeOrder",
                        "placeOrder order service", "src/main/java/com/acme/api/OrderService.java")));

        // pathFilter EXCLUDES the only match ⇒ ranked empty + probe recovers ⇒ probe runs.
        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                "placeOrder", null, null, controls(pathFilter(Set.of("src/test/**"))), null);

        assertThat(response.data()).isEmpty();
        assertThat(response.diagnostics()).containsExactly(SearchDiagnosticCodes.PATH_EXCLUDED_ALL);
        assertThat(lucene.candidateSearches.get())
                .as("path-excluded-all trigger path runs the primary search plus exactly one probe")
                .isEqualTo(2);
    }

    // ── helpers (mirror NegativeControlSearchPrecisionTest#indexed, with an injectable index) ──────

    private RetrievalService indexed(LuceneArtifactSearch lucene, List<Artifact> artifacts) {
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, "gen-1");
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build("gen-1", "gen-1", artifacts, List.of()));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest("gen-1", artifacts.size(), Map.of(), List.of(), List.of(),
                        "2026-05-27T00:00:00Z"));
        // Mark the generation CURRENT so the probe's explicit freshness gate is open — otherwise the
        // trigger-path control would never run the probe and the two-call assertion would be vacuous.
        return new RetrievalService(null, lucene, new GraphTraversalService(),
                graphStore, manifestStore, projectRoot).withFreshness("CURRENT");
    }

    private static Artifact method(String id, String name, String searchableText, String sourceLocation) {
        String qualified = id.substring(id.indexOf(':') + 1);
        return new Artifact(id, "java.method", "module", name, qualified, "summary " + name,
                searchableText, sourceLocation, Map.of(), "test", "gen-1",
                List.of(new Evidence("test", sourceLocation, 1, 1, "", "fixture", Confidence.EXACT)));
    }

    private static RetrievalControls controls(QueryFilters filters) {
        return new RetrievalControls(0.0, 50, 32768, 8, 8, 200, true, Set.of(), Set.of())
                .withQueryFilters(filters);
    }

    private static QueryFilters pathFilter(Set<String> globs) {
        return new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), TestScope.ANY, globs);
    }
}
