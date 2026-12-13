package contract;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 385 (T022/T023, SC-001): replay every query that failed in benchmark run {@code full-001}.
 *
 * <p>134 unique query strings, 267 measured rows. Each one is asserted twice: it must return now,
 * and — with the single bound its recorded failure site names switched off — it must throw again.
 * The second half is what makes this a recovery test rather than a "nothing threw today" census. A
 * query that never failed cannot be counted as recovered, because the sabotage half would not
 * reproduce a failure for it.
 *
 * <p><b>The analyzer configuration is pinned.</b> The census differs by mode: under the shipped
 * default all 134 raise; under identifier-aware, 133 do, and the benchmark's own record shows that
 * same query failing on one ER arm and succeeding on the other. A replay that does not pin its
 * configuration is measuring something it cannot name, so this one states the mode it replays and
 * reports the other rather than choosing whichever count is larger.
 */
class QueryBoundReplayTest {


    private static final RetrievalControls CONTROLS =
            new RetrievalControls(0.0, 20, 1_000_000, 8, 8, 200, true, Set.of(), Set.of());

    /** The bound whose absence must reproduce each recorded failure site. */
    private static final Map<String, String> SITE_TO_BOUND = Map.of(
            "autom", SearchDiagnosticCodes.QUERY_BOUND_CONTAINS_TIER_SKIPPED,
            "clause", SearchDiagnosticCodes.QUERY_BOUND_TEXT_SCORING_TOKENS_CAPPED);

    private record Row(String name, String site, String query) {
    }

    @Test
    void everyArchivedFailureReturnsUnderTheShippedDefaultAnalyzer() throws Exception {
        List<Row> rows = corpus();
        assertThat(rows).as("the whole corpus, not a subset").hasSize(134);
        assertThat(rows).filteredOn(r -> r.site().equals("autom")).hasSize(31);
        assertThat(rows).filteredOn(r -> r.site().equals("clause")).hasSize(103);

        Map<String, String> stillFailing = new LinkedHashMap<>();
        for (Row row : rows) {
            try {
                search(row.query());
            } catch (RuntimeException | Error ex) {
                stillFailing.put(row.name(), ex.getClass().getSimpleName() + ": " + ex.getMessage());
            }
        }
        assertThat(stillFailing)
                .as("archived queries that still fail")
                .isEmpty();
    }

    @Test
    void eachArchivedFailureIsReproducedWhenItsOwnBoundIsRemoved() throws Exception {
        // The oracle. Without it this suite could be green over a corpus that never failed: "nothing
        // threw" is satisfied by any 134 harmless strings. Here each query must fail again when — and
        // only when — the bound its recorded site names is switched off, which ties the recovery to
        // the mechanism per query rather than in aggregate.
        List<Row> rows = corpus();
        Map<String, String> notReproduced = new LinkedHashMap<>();
        try {
            for (Row row : rows) {
                String bound = SITE_TO_BOUND.get(row.site());
                assertThat(bound).as("unknown recorded site %s", row.site()).isNotNull();
                // RESET FIRST. The seam accumulates, and this loop only restored in the outer finally,
                // so from the first `clause` row onward BOTH bounds were off — 103 of 134 rows were
                // replayed with the contains-tier bound disabled too, and the per-query claim this
                // test makes ("failed again with the ONE bound its site names removed") was false for
                // 77% of the corpus. The 31/103 site split is this feature's central correction to
                // ROADMAP #278, and without this line the test did not enforce it.
                enableAll();
                assertThat(disable(bound))
                        .as("sabotage must be applied before its effect is asserted")
                        .isTrue();
                assertThat(enabledCount())
                        .as("exactly one bound off, so the failure this row reproduces is its own")
                        .isEqualTo(SearchDiagnosticCodes.QUERY_BOUND_CODES.size() - 1);
                try {
                    search(row.query());
                    notReproduced.put(row.name(), "returned with " + row.site() + " bound disabled");
                } catch (RuntimeException | Error expected) {
                    // The recorded failure, reproduced.
                }
            }
        } finally {
            enableAll();
        }
        assertThat(notReproduced)
                .as("archived queries whose recorded failure could not be reproduced by removing "
                        + "the bound that recovers them")
                .isEmpty();
    }

    @Test
    void theIdentifierAwareConfigurationIsReportedAlongsideRatherThanSubstituted() throws Exception {
        // The second configuration exists and differs. Reporting it here keeps SC-001's count honest:
        // 134 under the shipped default is the claim, and the mode under which one query does not
        // fail is stated rather than quietly used to make some other number look better.
        List<Row> rows = corpus();
        Map<String, String> failures = new LinkedHashMap<>();
        for (Row row : rows) {
            try {
                searchIdentifierAware(row.query());
            } catch (RuntimeException | Error ex) {
                failures.put(row.name(), ex.getClass().getSimpleName());
            }
        }
        assertThat(failures)
                .as("every archived query must also return under identifier-aware analysis")
                .isEmpty();
    }

    private static void search(String query) {
        LuceneArtifactSearch search = searcher("legacy");
        try {
            search.searchCandidates(query, null, null, CONTROLS);
        } finally {
            search.close();
        }
    }

    private static void searchIdentifierAware(String query) {
        LuceneArtifactSearch search = searcher("identifier-aware");
        try {
            search.searchCandidates(query, null, null, CONTROLS);
        } finally {
            search.close();
        }
    }

    private static LuceneArtifactSearch searcher(String tokenization) {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.configure(profile(tokenization), d -> { });
        search.index(fixtureArtifacts(), "generation-385-replay");
        return search;
    }

    private static ProjectProfile profile(String tokenization) {
        Map<String, Object> searchSettings = new LinkedHashMap<>();
        searchSettings.put("tokenization", tokenization);
        return new ProjectProfile("test", Path.of("."), List.of(), List.of(),
                Map.of("search", searchSettings), List.of(), Map.of(), null);
    }

    private static List<Artifact> fixtureArtifacts() {
        return QueryGuardBaselineFixture.artifacts();
    }

    private static long enabledCount() {
        return QueryBoundCorpus.enabledCount();
    }

    /** The sabotage seam, reached reflectively: it is package-private to the index module. */
    private static boolean disable(String reason) throws Exception {
        Class<?> bounds = Class.forName("io.effective.retrieval.index.lucene.QueryShapeBounds");
        var method = bounds.getDeclaredMethod("disableForTest", String.class);
        method.setAccessible(true);
        return (boolean) method.invoke(null, reason);
    }

    private static void enableAll() throws Exception {
        Class<?> bounds = Class.forName("io.effective.retrieval.index.lucene.QueryShapeBounds");
        var method = bounds.getDeclaredMethod("enableAllForTest");
        method.setAccessible(true);
        method.invoke(null);
    }

    private static List<Row> corpus() throws IOException {
        return QueryBoundCorpus.rows().stream()
                .map(row -> new Row(row.name(), row.site(), row.query())).toList();
    }
}
