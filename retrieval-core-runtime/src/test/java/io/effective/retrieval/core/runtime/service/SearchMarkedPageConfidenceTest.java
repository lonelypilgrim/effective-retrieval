package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.ResponseConfidence;
import io.effective.retrieval.core.api.model.ResponseConfidenceCalculator;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 516 (FR-001, FR-002, FR-005, US1–US3): through the real {@link RetrievalService} (Lucene index and
 * graph snapshot), a page the read model marks as an honest negative states it in its summary, and its
 * {@code responseConfidence} counts only the rows the request matched.
 *
 * <p>The fixture is the brief's shape in miniature: a DAO class whose page expands to the controller that calls it. Each marked case asserts that its page really holds a GRAPH row, so the basis rule decides the value
 * (TQ-001). The expected basis is computed here from the page's own non-GRAPH rows, independently of the
 * production helper.
 */
class SearchMarkedPageConfidenceTest {

    private static final String GEN = "gen-516";
    private static final String SUFFIX = "; none is named by the request (noExactMatch)";

    @TempDir
    Path projectRoot;

    private RetrievalService service;

    @BeforeEach
    void setUp() {
        List<Artifact> artifacts = List.of(
                artifact("java.class:com.acme.storage.MybatisStorageDao", "java.class", "MybatisStorageDao",
                        "com.acme.storage.MybatisStorageDao", "src/main/java/com/acme/storage/MybatisStorageDao.java",
                        "mybatis storage dao reads custody rows"),
                artifact("java.class:com.acme.storage.StorageAudit", "java.class", "StorageAudit",
                        "com.acme.storage.StorageAudit", "src/main/java/com/acme/storage/StorageAudit.java",
                        "storage audit trail"),
                // A method named after a common word, as on every real index: it makes 369's token check
                // silent on any name containing the piece "storage", which is where 507's name arm fires.
                artifact("java.method:com.acme.storage.StorageAudit#storage()", "java.method", "storage",
                        "com.acme.storage.StorageAudit#storage()",
                        "src/main/java/com/acme/storage/StorageAudit.java", "storage returns the audit store"),
                artifact("java.class:com.acme.ledger.LedgerController", "java.class", "LedgerController",
                        "com.acme.ledger.LedgerController", "src/main/java/com/acme/ledger/LedgerController.java",
                        "ledger controller posts entries"));
        // The caller's edge is EXACT, so the appendix row it adds carries EXACT while every lexical row is
        // HEURISTIC (the evidence band below): the brief's GRAPH-row-raises-highest shape.
        List<Link> links = List.of(
                link("java.class:com.acme.ledger.LedgerController", "java.class:com.acme.storage.MybatisStorageDao",
                        "calls", Confidence.EXACT));
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        GraphSnapshotStore graphStore = new GraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        lucene.index(artifacts, GEN);
        graphStore.save(IndexingCoordinator.graphSnapshotPath(projectRoot),
                graphStore.build(GEN, GEN, artifacts, links));
        manifestStore.save(IndexingCoordinator.manifestPath(projectRoot),
                new IndexingManifest(GEN, artifacts.size(), Map.of(), List.of(), List.of(), "2026-11-28T00:00:00Z"));
        service = new RetrievalService(null, lucene, new GraphTraversalService(), graphStore, manifestStore,
                projectRoot);
    }

    private static RetrievalControls controls() {
        return new RetrievalControls(0.0, 10, 1 << 20, 8, 8, 200, true, Set.of(), Set.of()).withGraphExpand(true);
    }

    private AgentNavigationResponse<RankedResult> search(String query, RetrievalControls controls) {
        return service.searchArtifactsForAgent(query, null, null, controls, null);
    }

    /** The two carriers of 507's decision, as the payload and the CLI read them. */
    private static boolean carriesTheMarker(AgentNavigationResponse<RankedResult> page) {
        return page.queryGrounding() != null || page.refinementHints().stream()
                .anyMatch(hint -> SearchDiagnosticCodes.NO_EXACT_MATCH.equals(hint.reason()));
    }

    private static ResponseConfidence requestMatchedBasis(List<RankedResult> rows) {
        return ResponseConfidenceCalculator.fromRankedResults(
                rows.stream().filter(row -> row.matchPhase() != MatchPhase.GRAPH).toList());
    }

    private static long graphRows(AgentNavigationResponse<RankedResult> page) {
        return page.data().stream().filter(row -> row.matchPhase() == MatchPhase.GRAPH).count();
    }

    private static void assertMarked(AgentNavigationResponse<RankedResult> page, String what) {
        assertThat(carriesTheMarker(page)).as("%s: the read model marked the page", what).isTrue();
        assertThat(page.summary()).as("%s: FR-005", what).isEqualTo(page.data().size() + " ranked result(s)" + SUFFIX);
        assertThat(page.responseConfidence()).as("%s: FR-002", what).isEqualTo(requestMatchedBasis(page.data()));
    }

    private static void assertUnmarked(AgentNavigationResponse<RankedResult> page, String what) {
        assertThat(carriesTheMarker(page)).as("%s: not marked", what).isFalse();
        assertThat(page.summary()).as("%s: the merge-base summary", what)
                .isEqualTo(page.data().size() + " ranked result(s)");
        assertThat(page.responseConfidence()).as("%s: the all-rows confidence", what)
                .isEqualTo(ResponseConfidenceCalculator.fromRankedResults(page.data()));
    }

    @Test
    void theGroundingArmLeavesTheGraphRowOutOfTheConfidence() {
        AgentNavigationResponse<RankedResult> page = search("MybatisDaoXqz", controls());

        assertThat(page.queryGrounding()).as("369's token check fired").isNotNull();
        assertThat(graphRows(page)).as("the page expands to the caller, so the rule decides").isPositive();
        assertMarked(page, "grounding arm");
        assertThat(page.responseConfidence()).as("the GRAPH row's band no longer counts")
                .isNotEqualTo(ResponseConfidenceCalculator.fromRankedResults(page.data()));
    }

    @Test
    void theNameArmLeavesTheGraphRowOutOfTheConfidence() {
        // The piece "storage" is an indexed name (so 369 is silent), but no artifact has this name.
        AgentNavigationResponse<RankedResult> page = search("MybatisStorageDaoV2", controls());

        assertThat(page.queryGrounding()).as("369 is silent: a piece is an indexed name").isNull();
        assertThat(graphRows(page)).isPositive();
        assertMarked(page, "name arm");
        assertThat(page.responseConfidence()).as("the GRAPH row's band no longer counts (pre-impl gate r1 Optional)")
                .isNotEqualTo(ResponseConfidenceCalculator.fromRankedResults(page.data()));
    }

    @Test
    void aPositivePageWithAGraphRowIsUnchanged() {
        AgentNavigationResponse<RankedResult> page = search("MybatisStorageDao", controls());

        assertThat(page.data().get(0).artifactId()).isEqualTo("java.class:com.acme.storage.MybatisStorageDao");
        assertThat(graphRows(page)).isPositive();
        assertUnmarked(page, "positive page");
    }

    @Test
    void aMultiWordQueryWhoseWordsExistIsUnchanged() {
        assertUnmarked(search("storage audit", controls()), "existing words");
    }

    @Test
    void minConfidenceExactLeavingOnlyGraphRowsGivesTheNeutralBasis() {
        AgentNavigationResponse<RankedResult> unfiltered = search("MybatisDaoXqz", controls());
        AgentNavigationResponse<RankedResult> page = search("MybatisDaoXqz",
                controls().withMinConfidence(Confidence.EXACT));

        assertThat(unfiltered.data()).extracting(RankedResult::matchPhase).contains(MatchPhase.BM25);
        assertThat(page.data()).as("only the GRAPH row carries EXACT").isNotEmpty()
                .allMatch(row -> row.matchPhase() == MatchPhase.GRAPH);
        assertMarked(page, "minConfidence EXACT");
        assertThat(page.responseConfidence()).isEqualTo(ResponseConfidence.neutral());
    }

    @Test
    void aPhaseFilterRunsFirstAndTheBasisCoversWhatIsLeft() {
        AgentNavigationResponse<RankedResult> page = search("MybatisDaoXqz",
                controls().withPhaseFilter(Set.of(MatchPhase.GRAPH)));

        assertThat(graphRows(page)).isZero();
        assertMarked(page, "GRAPH filtered out");
        assertThat(page.responseConfidence()).isEqualTo(ResponseConfidenceCalculator.fromRankedResults(page.data()));
    }

    @Test
    void everyPageOfAMarkedRequestObeysTheRuleOverItsOwnRows() {
        RetrievalControls oneRow = controls().withMaxResults(1);
        AgentNavigationResponse<RankedResult> first = search("MybatisDaoXqz", oneRow);
        assertMarked(first, "page 1");
        String cursor = first.pageInfo().cursor();
        assertThat(cursor).as("the marked request has a second page").isNotBlank();

        AgentNavigationResponse<RankedResult> second = service.searchArtifactsForAgent("MybatisDaoXqz", null,
                null, oneRow, cursor);

        assertMarked(second, "page 2");
        assertThat(second.summary()).isEqualTo("1 ranked result(s)" + SUFFIX);
    }

    @Test
    void theSummarySuffixAppearsExactlyWhereTheMarkerCarriersDo() {
        // D1: one decision. Across marked and unmarked requests, the suffix and 507's carriers never disagree.
        for (String query : List.of("MybatisDaoXqz", "MybatisStorageDaoV2", "MybatisStorageDao",
                "LedgerController", "storage audit", "zzqv", "")) {
            AgentNavigationResponse<RankedResult> page = search(query, controls());
            assertThat(page.summary().endsWith(SUFFIX)).as("'%s'", query).isEqualTo(carriesTheMarker(page));
        }
    }

    private static Artifact artifact(String id, String kind, String name, String qualifiedName, String path,
            String text) {
        Evidence evidence = new Evidence("fixture", path, 1, 3, name, "fixture", Confidence.HEURISTIC);
        return new Artifact(id, kind, "acme", name, qualifiedName, "summary " + name, text, path + ":L1-L3",
                Map.of(), "fixture", GEN, List.of(evidence));
    }

    private static Link link(String from, String to, String type, Confidence confidence) {
        Evidence evidence = new Evidence("fixture", "src/main/java/com/acme/ledger/LedgerController.java", 4, 4,
                from + " -> " + to, "fixture", confidence);
        return new Link(from + "|" + type + "|" + to, from, to, type, confidence, "fixture", Map.of(), "fixture",
                GEN, List.of(evidence));
    }
}
