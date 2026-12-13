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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 226 (T018, FR-011, D-REV5): REAL-Lucene-backed coverage for the
 * {@code filter.path_excluded_all} honest-emptiness signal — the in-memory fallback
 * ({@link PathFilterExcludedAllDiagnosticTest}) has no BM25 phase, so the {@code bm25Suppressed}
 * gate in {@link RetrievalService#pathExcludedAllProbe} is structurally unreachable there and is
 * verified HERE over a real index built by {@link LuceneArtifactSearch}.
 *
 * <p>Three fixtures, each asserting the EXACT ordered {@code diagnostics} list (and the paired
 * {@code RefinementHint} where it applies):
 * <ul>
 *   <li><b>A (trigger):</b> a query matching ≥2 artifacts whose {@code sourceLocation} differs, with
 *       a {@code pathFilter} glob matching NONE of them ⇒ the probe (pathFilter stripped) recovers ⇒
 *       {@code filter.path_excluded_all} fires on BOTH carriers.</li>
 *   <li><b>B (BM25-suppression precedence):</b> a corpus + query whose candidate set is entirely
 *       BM25 with no genuine name support, so {@link Bm25SuppressionPolicy} empties the page
 *       ({@code bm25Suppressed}), WITH a {@code pathFilter} present ⇒ the authoritative
 *       {@code retrieval.bm25_suppressed} branch owns the empty result and
 *       {@code filter.path_excluded_all} is ABSENT.</li>
 *   <li><b>C (true-empty control):</b> a {@code pathFilter} present but the query genuinely matches
 *       nothing even with the pathFilter stripped ⇒ the probe does NOT recover ⇒
 *       {@code filter.path_excluded_all} ABSENT, bare {@code retrieval.no_results}.</li>
 * </ul>
 *
 * <p>Trigger semantics + exact diagnostic lists only — NOT byte-identity to the in-memory backend
 * (the fallback is intentionally looser, D-REV5).
 */
class PathExcludedAllLuceneTriggerTest {

    @TempDir
    Path projectRoot;

    // ── Fixture A: real-Lucene trigger ───────────────────────────────────────────────────────────

    @Test
    void pathFilterExcludingAllRealLuceneMatchesEmitsSignalOnBothCarriers() {
        // Two artifacts whose NAME is a genuine identifier match for the query (probe/exact anchor — so
        // suppression never fires), sitting at DISTINCT source locations both under src/main.
        RetrievalService service = indexed(List.of(
                method("java.method:com.acme.api.OrderService#placeOrder()", "placeOrder",
                        "placeOrder order service", "src/main/java/com/acme/api/OrderService.java"),
                method("java.method:com.acme.api.OrderRepository#placeOrder()", "placeOrder",
                        "placeOrder order repository", "src/main/java/com/acme/api/OrderRepository.java")));

        // The pathFilter scopes to src/test/** — matches NEITHER matched artifact ⇒ excludes all.
        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                "placeOrder", null, null, controls(pathFilter(Set.of("src/test/**"))), null);

        assertThat(response.data()).isEmpty();
        assertThat(response.diagnostics()).containsExactly(SearchDiagnosticCodes.PATH_EXCLUDED_ALL);
        assertThat(response.refinementHints())
                .filteredOn(hint -> hint.reason().equals(SearchDiagnosticCodes.PATH_EXCLUDED_ALL))
                .singleElement()
                .satisfies(hint -> {
                    assertThat(hint.reason()).isEqualTo(SearchDiagnosticCodes.PATH_EXCLUDED_ALL);
                    assertThat(hint.suggestedPatch()).isNotEmpty();
                    assertThat(hint.expectedEffect()).isNotBlank();
                    assertThat(hint.expectedEffect()).contains("pathFilter");
                });
    }

    // ── Fixture B: BM25-suppression precedence (FR-011) — the key untested gate ───────────────────

    @Test
    void bm25SuppressedEmptyWithPathFilterEmitsSuppressionNotPathExcludedAll() {
        // Mirror NegativeControlSearchPrecisionTest: three java.method rows sharing the generic body
        // token "method"/"handle" in searchableText, so a nonsense query reaches the BM25 fallback —
        // but NO query token is a whole NAME token ⇒ an all-BM25 set with zero genuine support, which
        // Bm25SuppressionPolicy empties (bm25Suppressed=true). All rows live under src/main.
        RetrievalService service = indexed(List.of(
                method("java.method:com.acme.security.AccessGuard#authorizeUser()", "authorizeUser",
                        "authorize user lookup method handle", "src/main/java/com/acme/security/AccessGuard.java"),
                method("java.method:com.acme.security.AccessGuard#hasPrivilege()", "hasPrivilege",
                        "check privilege lookup method guard", "src/main/java/com/acme/security/AccessGuard.java"),
                method("java.method:com.acme.security.AccessGuard#revokeAccess()", "revokeAccess",
                        "revoke access lookup method handle", "src/main/java/com/acme/security/AccessGuard.java")));

        // A satisfiable pathFilter that RETAINS the rows (src/main/**) is present, so they survive the
        // Lucene path filter, reach the BM25 fallback, and are SUPPRESSED (all-BM25, zero name support)
        // ⇒ ranked empty due to bm25Suppressed. The probe gate returns false when bm25Suppressed, so
        // the authoritative bm25_suppressed branch owns the empty result and filter.path_excluded_all
        // is ABSENT even though a satisfiable pathFilter is present. (A path-EXCLUDING glob here would
        // empty the candidate set BEFORE suppression — that would be plain no_results, a different
        // path; retaining the rows is what exercises the bm25-vs-path PRECEDENCE gate.)
        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                "NoSuchOpenmrsMethodXYZ", null, null, controls(pathFilter(Set.of("src/main/**"))), null);

        assertThat(response.data()).isEmpty();
        assertThat(response.diagnostics()).containsExactly("retrieval.bm25_suppressed");
        assertThat(response.diagnostics()).doesNotContain(SearchDiagnosticCodes.PATH_EXCLUDED_ALL);
        assertThat(response.refinementHints())
                .noneMatch(hint -> hint.reason().equals(SearchDiagnosticCodes.PATH_EXCLUDED_ALL));
    }

    // ── Fixture C: real-Lucene true-empty control (probe does not recover) ────────────────────────

    @Test
    void pathFilterPresentButQueryGenuinelyEmptyEvenWithoutPathEmitsNoResults() {
        RetrievalService service = indexed(List.of(
                method("java.method:com.acme.api.OrderService#placeOrder()", "placeOrder",
                        "placeOrder order service", "src/main/java/com/acme/api/OrderService.java")));

        // The query matches no artifact name or content, so stripping the pathFilter recovers nothing —
        // the probe is false ⇒ bare no_results, not filter.path_excluded_all.
        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent(
                "ZzzzNoSuchSymbolQqqq", null, null, controls(pathFilter(Set.of("src/main/**"))), null);

        assertThat(response.data()).isEmpty();
        assertThat(response.diagnostics()).containsExactly("retrieval.no_results");
        assertThat(response.diagnostics()).doesNotContain(SearchDiagnosticCodes.PATH_EXCLUDED_ALL);
        assertThat(response.refinementHints())
                .noneMatch(hint -> hint.reason().equals(SearchDiagnosticCodes.PATH_EXCLUDED_ALL));
    }

    // ── helpers (mirror NegativeControlSearchPrecisionTest#indexed) ───────────────────────────────

    private RetrievalService indexed(List<Artifact> artifacts) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, "gen-1");
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build("gen-1", "gen-1", artifacts, List.of()));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest("gen-1", artifacts.size(), Map.of(), List.of(), List.of(),
                        "2026-05-27T00:00:00Z"));
        // The probe's freshness gate (RetrievalService#pathExcludedAllProbe) requires an explicit
        // freshness == "CURRENT" — a wired service's field defaults to NOT_INDEXED until set, so a
        // real-corpus trigger MUST mark the generation current (mirrors the in-memory fixture).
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
