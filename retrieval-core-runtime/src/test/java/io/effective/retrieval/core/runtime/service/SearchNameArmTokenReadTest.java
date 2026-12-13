package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RefinementHint;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolOutcome;
import io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolRequest;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.index.lucene.TokenNearMissCandidate;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 515 (US3, FR-007, FR-008) — search keeps 507's marker and pointer; only the pointer's sentence
 * changes, and neither the name arm nor subject seeding performs the token near-miss read. The counting
 * seam is on the Lucene instance the service serves from.
 */
class SearchNameArmTokenReadTest {

    static final String HINT_TEXT = "resolve_symbol on this name returns nearMisses (up to 5 indexed names "
            + "within edit distance 2, each with its distance) and tokenNearMisses (up to 5 indexed names built "
            + "from pieces of this name, each with the pieces it adds).";

    @TempDir
    Path projectRoot;

    private LuceneArtifactSearch lucene;
    private RetrievalService service;

    @BeforeEach
    void setUp() {
        lucene = new LuceneArtifactSearch();
        lucene.index(List.of(
                artifact("sql.table:CUSTODY_TXN", "sql.table", "CUSTODY_TXN"),
                artifact("sql.table:SETTLEMENT_TXN", "sql.table", "SETTLEMENT_TXN")), "generation-515");
        service = new RetrievalService(null, lucene, new GraphTraversalService(), new GraphSnapshotStore(),
                new IndexingManifestStore(), projectRoot);
    }

    @Test
    void aFiringPageCarriesTheTwoListSentenceAndPerformsNoTokenRead() {
        AgentNavigationResponse<RankedResult> page = service.searchArtifactsForAgent("CUSTODY_TXN_V2", null,
                "custody", controls(), null);

        RefinementHint pointer = page.refinementHints().stream()
                .filter(hint -> SearchDiagnosticCodes.NO_EXACT_MATCH.equals(hint.reason()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("the 507 name arm must fire on CUSTODY_TXN_V2"));
        assertThat(pointer.expectedEffect()).isEqualTo(HINT_TEXT);
        assertThat(pointer.suggestedPatch()).isEqualTo(Map.of("tool", "resolve_symbol", "name", "CUSTODY_TXN_V2"));
        assertThat(lucene.tokenNearMissReadsForTests()).as("FR-008: the name arm never reads token rows").isZero();
    }

    @Test
    void subjectSeedingPerformsNoTokenRead() {
        service.searchArtifactsForAgent("CUSTODY_TXN_V2 settlement", null, "custody",
                NamedAnchorFixtures.controls(), null);

        assertThat(lucene.tokenNearMissReadsForTests()).isZero();
    }

    @Test
    void aDirectResolveOfTheSameNameReadsOnceAndReturnsTheTable() {
        service.searchArtifactsForAgent("CUSTODY_TXN_V2", null, "custody", controls(), null);

        ResolveSymbolOutcome outcome = service.resolveSymbol(new ResolveSymbolRequest("CUSTODY_TXN_V2", null, null));

        assertThat(outcome.tokenNearMisses()).containsExactly(
                new TokenNearMissCandidate("CUSTODY_TXN", "sql.table:CUSTODY_TXN", List.of("v", "2")));
        assertThat(lucene.tokenNearMissReadsForTests()).isEqualTo(1);
    }

    private static RetrievalControls controls() {
        return new RetrievalControls(0.0, 10, 32768, 8, 8, 200, true, Set.of(), Set.of());
    }

    private static Artifact artifact(String id, String kind, String name) {
        Evidence evidence = new Evidence("p", "db/schema.sql", 1, 1, name, "fixture", Confidence.EXACT);
        return new Artifact(id, kind, "db", name, name, "table " + name, "table " + name,
                "db/schema.sql:L1", Map.of(), "p", "generation-515", List.of(evidence));
    }
}
