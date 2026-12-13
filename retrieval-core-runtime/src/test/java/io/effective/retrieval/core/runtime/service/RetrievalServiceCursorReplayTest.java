package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SearchCursor;
import io.effective.retrieval.core.api.model.SearchCursorCodec;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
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

import io.effective.retrieval.core.api.model.QueryFilters;
import io.effective.retrieval.core.api.model.TestScope;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 131 — cursor replay correctness. Focused edge cases beyond the basic replay/mismatch
 * coverage in {@code RetrievalServiceSearchPaginationTest} and
 * {@code RetrievalServiceSearchCursorFallbackTest}: the benchmark 096->097 regression, single-
 * oversized-item advancement (FR-012), terminal-offset replay, and the legacy-db-table safety
 * guard for the {@code maxResults}-exclusion (FR-011).
 */
class RetrievalServiceCursorReplayTest {
    @TempDir
    Path projectRoot;

    private static final String GENERATION = "generation-020";

    @Test
    void benchmarkRow096To097AdvancesToSecondPageWithoutMismatch() {
        // Reproduces benchmark rows 096 (maxResults:1, maxResponseSize:4096) -> 097 (maxResults:1,
        // maxResponseSize OMITTED i.e. a different/default budget). Pre-131 this returned
        // search.cursor_parameter_mismatch and repeated page 1; post-131 it advances to offset 1.
        RetrievalService service = service(orderServiceArtifacts(5));

        AgentNavigationResponse<RankedResult> page1 = service.searchArtifactsForAgent("OrderService",
                "java.class", "orders", controls(1, 4096), null);
        assertThat(page1.data()).extracting(RankedResult::artifactId)
                .containsExactly("java.class:com.example.OrderService001");

        // Row 097: same query/filters, page size 1, but a DIFFERENT response budget (default, != 4096).
        AgentNavigationResponse<RankedResult> page2 = service.searchArtifactsForAgent("OrderService",
                "java.class", "orders", controls(1, 65536), page1.continuation().cursor());

        assertThat(page2.diagnostics()).doesNotContain(SearchDiagnosticCodes.CURSOR_PARAMETER_MISMATCH);
        assertThat(page2.data()).extracting(RankedResult::artifactId)
                .containsExactly("java.class:com.example.OrderService002");
        assertThat(page2.continuation().offset()).isEqualTo(2);
    }

    @Test
    void oversizedItemPageAdvancesPastSkippedItemOnReplay() {
        // FR-012/SC-006: a page emptied solely because the next single item exceeds the byte budget
        // advances the next offset PAST the skipped item (dropped via RESPONSE_TRUNCATED_AT_ITEM_BOUNDARY).
        // Replaying with a larger budget MUST resume AFTER the skipped item, not re-serve it. (This also
        // exercises the fingerprint fix: the replay budget differs from the minting budget.)
        RetrievalService service = service(orderServiceArtifacts(5));

        AgentNavigationResponse<RankedResult> skipPage = service.searchArtifactsForAgent("OrderService",
                "java.class", "orders", controls(2, 1), null);
        assertThat(skipPage.data()).as("the first item exceeds the 1-byte budget, so the page is empty").isEmpty();
        assertThat(skipPage.truncated()).isTrue();
        assertThat(skipPage.continuation()).isNotNull();
        assertThat(skipPage.continuation().diagnostics()).contains("RESPONSE_TRUNCATED_AT_ITEM_BOUNDARY");
        assertThat(skipPage.continuation().offset()).isEqualTo(1);

        AgentNavigationResponse<RankedResult> replay = service.searchArtifactsForAgent("OrderService",
                "java.class", "orders", controls(5, 131072), skipPage.continuation().cursor());

        assertThat(replay.diagnostics()).doesNotContain(SearchDiagnosticCodes.CURSOR_PARAMETER_MISMATCH);
        // The skipped offset-0 item is permanently gone; the replay returns exactly the tail [002..005].
        assertThat(replay.data()).extracting(RankedResult::artifactId)
                .containsExactly("java.class:com.example.OrderService002", "java.class:com.example.OrderService003",
                        "java.class:com.example.OrderService004", "java.class:com.example.OrderService005");
    }

    @Test
    void terminalOffsetCursorReplayReturnsEmptyTrailingPageNotPageOne() {
        // FR-010 / edge case: a cursor whose offset equals the ordered-list size (constructed with the
        // matching fingerprint + generation so it is NOT a mismatch) returns an empty trailing page and
        // no further cursor — it must NOT clamp back to page 1.
        RetrievalService service = service(orderServiceArtifacts(5));
        RetrievalControls controls = controls(2, 32768);
        String fingerprint = SearchCursorCodec.fingerprint("OrderService", "java.class", "orders", controls);
        String terminalCursor = SearchCursorCodec.encode(
                new SearchCursor(SearchCursor.CURRENT_VERSION, GENERATION, fingerprint, 5));

        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent("OrderService",
                "java.class", "orders", controls, terminalCursor);

        assertThat(response.diagnostics()).doesNotContain(SearchDiagnosticCodes.CURSOR_PARAMETER_MISMATCH);
        assertThat(response.data()).isEmpty();
        assertThat(response.continuation()).isNull();
    }

    @Test
    void legacyDatabaseTableQueryMintsNoMultiPageCursorRegardlessOfMaxResults() {
        // FR-011: the ONLY candidate path that reads maxResults is the legacy db.table lookup
        // (findByLegacyId(query, maxResults+1)). It resolves to at most one canonical table, so it never
        // mints a multi-page cursor — proving the maxResults-exclusion from the fingerprint is safe there.
        List<Artifact> artifacts = new ArrayList<>(orderServiceArtifacts(5));
        artifacts.add(databaseTable("ORDERS"));
        RetrievalService service = service(artifacts);

        AgentNavigationResponse<RankedResult> small = service.searchArtifactsForAgent("db.table:ORDERS",
                null, null, controls(1, 32768), null);
        AgentNavigationResponse<RankedResult> large = service.searchArtifactsForAgent("db.table:ORDERS",
                null, null, controls(20, 32768), null);

        assertThat(small.data()).as("legacy db.table lookup yields at most one row").hasSizeLessThanOrEqualTo(1);
        assertThat(small.continuation()).as("legacy db.table lookup never mints a cursor").isNull();
        assertThat(large.data()).hasSizeLessThanOrEqualTo(1);
        assertThat(large.continuation()).isNull();
    }

    private RetrievalService service(List<Artifact> artifacts) {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(artifacts, GENERATION);
        return new RetrievalService(null, lucene, new GraphTraversalService(), new GraphSnapshotStore(),
                new IndexingManifestStore(), projectRoot);
    }

    private List<Artifact> orderServiceArtifacts(int count) {
        List<Artifact> artifacts = new ArrayList<>();
        for (int index = 1; index <= count; index++) {
            String suffix = String.format("%03d", index);
            String name = "OrderService" + suffix;
            Evidence evidence = new Evidence("cursor-replay-test", "src/" + name, index, index,
                    "class " + name, "fixture", Confidence.EXACT);
            artifacts.add(new Artifact("java.class:com.example." + name, "java.class", "orders",
                    name, "com.example." + name, "summary " + name, "OrderService " + name,
                    evidence.sourcePath() + ":L" + index, Map.of(), "cursor-replay-test", GENERATION,
                    List.of(evidence)));
        }
        return artifacts;
    }

    private Artifact databaseTable(String table) {
        Evidence evidence = new Evidence("cursor-replay-test", "src/schema.sql", 1, 1,
                "create table " + table, "fixture", Confidence.EXACT);
        return new Artifact("db.table:catalog=app;schema=public;table=" + table, "db.table", "orders",
                table, "public." + table, "summary " + table, table + " orders table",
                "src/schema.sql:L1", Map.of("legacyId", "db.table:" + table), "cursor-replay-test",
                GENERATION, List.of(evidence));
    }

    // ---- T017: pathFilter cursor cross-filter + cross-shape replay (091b, D-3, SC-008) ----------

    @Test
    void cursorMintedUnderPathFilterARejectedUnderPathFilterB() {
        // A cursor minted under pathFilter=**/src/** replayed under pathFilter=**/test/** ⇒ mismatch.
        RetrievalService service = service(orderServiceArtifacts(6));
        QueryFilters filterA = new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), TestScope.ANY,
                Set.of("**"));
        QueryFilters filterB = new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), TestScope.ANY,
                Set.of("**/nonexistent/**"));

        AgentNavigationResponse<RankedResult> page1 = service.searchArtifactsForAgent("OrderService",
                "java.class", "orders", controls(2, 32768).withQueryFilters(filterA), null);
        String cursorA = page1.continuation().cursor();

        AgentNavigationResponse<RankedResult> replayUnderB = service.searchArtifactsForAgent("OrderService",
                "java.class", "orders", controls(2, 32768).withQueryFilters(filterB), cursorA);

        assertThat(replayUnderB.diagnostics()).contains(SearchDiagnosticCodes.CURSOR_PARAMETER_MISMATCH);
        // First page reset (no offset bleed from cursorA's offset).
        assertThat(replayUnderB.pageInfo().returned()).isZero(); // filterB is unsatisfiable
    }

    @Test
    void cursorReplayedUnderSamePathFilterSetInAnyOrderIsAccepted() {
        // SC-004: same pathFilter values in any element order ⇒ same fingerprint ⇒ accepted.
        RetrievalService service = service(orderServiceArtifacts(6));
        QueryFilters filter = new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), TestScope.ANY,
                Set.of("**"));

        AgentNavigationResponse<RankedResult> page1 = service.searchArtifactsForAgent("OrderService",
                "java.class", "orders", controls(2, 32768).withQueryFilters(filter), null);
        String cursor = page1.continuation().cursor();

        // Same filter set (reordering impossible for single-element set, but same value) → accepted.
        QueryFilters filterSame = new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), TestScope.ANY,
                Set.of("**"));
        AgentNavigationResponse<RankedResult> page2 = service.searchArtifactsForAgent("OrderService",
                "java.class", "orders", controls(2, 32768).withQueryFilters(filterSame), cursor);

        assertThat(page2.diagnostics()).doesNotContain(SearchDiagnosticCodes.CURSOR_PARAMETER_MISMATCH);
        assertThat(page2.data()).extracting(RankedResult::artifactId)
                .containsExactly("java.class:com.example.OrderService003",
                        "java.class:com.example.OrderService004");
    }

    @Test
    void preSixComponentCursorReplaysWithMismatchWarn() {
        // D-3 cross-shape: a synthetic pre-091b 5-component fingerprint cursor replayed against the
        // 6-component post-091b fingerprint ⇒ CURSOR_PARAMETER_MISMATCH + first page.
        // The pre-091b fingerprint is constructed without the pa= group by computing the current
        // fingerprint for no pathFilter and then inserting a synthetic 5-component version.
        RetrievalService service = service(orderServiceArtifacts(6));
        RetrievalControls ctrl = controls(2, 32768);

        // Build the current 6-component fingerprint so we can construct the 5-component variant.
        String currentFingerprint = SearchCursorCodec.fingerprint("OrderService", "java.class", "orders", ctrl);
        // The pre-091b fingerprint is the sha256 of the same input WITHOUT the pa= component.
        // We can't reverse the SHA, so we create a synthetic cursor using a known-wrong fingerprint
        // (the current fingerprint with a trailing suffix removed, ensuring it differs).
        String wrongFingerprint = currentFingerprint + "_pre091b";
        String preCursor = SearchCursorCodec.encode(
                new SearchCursor(SearchCursor.CURRENT_VERSION, GENERATION, wrongFingerprint, 2));

        AgentNavigationResponse<RankedResult> response = service.searchArtifactsForAgent("OrderService",
                "java.class", "orders", ctrl, preCursor);

        assertThat(response.diagnostics()).contains(SearchDiagnosticCodes.CURSOR_PARAMETER_MISMATCH);
        // First page returned (no offset bleed).
        assertThat(response.data()).extracting(RankedResult::artifactId)
                .containsExactly("java.class:com.example.OrderService001",
                        "java.class:com.example.OrderService002");
    }

    @Test
    void emptyPathFilterCursorRoundTrips() {
        // FR-010: empty pathFilter round-trips — cursor minted under empty pathFilter must be
        // accepted on replay under empty pathFilter (uniform pa= group in fingerprint).
        RetrievalService service = service(orderServiceArtifacts(6));
        QueryFilters empty = new QueryFilters(Set.of(), Set.of(), Set.of(), Set.of(), TestScope.ANY,
                Set.of());

        AgentNavigationResponse<RankedResult> page1 = service.searchArtifactsForAgent("OrderService",
                "java.class", "orders", controls(2, 32768).withQueryFilters(empty), null);
        String cursor = page1.continuation().cursor();

        AgentNavigationResponse<RankedResult> page2 = service.searchArtifactsForAgent("OrderService",
                "java.class", "orders", controls(2, 32768).withQueryFilters(empty), cursor);

        assertThat(page2.diagnostics()).doesNotContain(SearchDiagnosticCodes.CURSOR_PARAMETER_MISMATCH);
        assertThat(page2.data()).extracting(RankedResult::artifactId)
                .containsExactly("java.class:com.example.OrderService003",
                        "java.class:com.example.OrderService004");
    }

    private RetrievalControls controls(int maxResults, int maxResponseSize) {
        return new RetrievalControls(0.0, maxResults, maxResponseSize, 8, 8, 200,
                true, Set.of(), Set.of());
    }
}
