package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import io.effective.retrieval.core.api.model.QueryBound;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntFunction;
import org.apache.lucene.analysis.standard.StandardAnalyzer;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.StringField;
import org.apache.lucene.document.TextField;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.TermQuery;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Feature 388 (T012, FR-002/C13a, FR-012): the refusal-catching helper, at the helper level, over the
 * real {@code withFilters} shape — {@code MUST(disjunction) + FILTER…} — on a private index.
 *
 * <p>The point of asking at this level: the pure prefix search cannot see WHAT was rewritten. A
 * helper that rewrote the inner disjunction alone would accept 1,023 clauses, the following search
 * would refuse, and every test above the helper would either see the throw or — with a second catch —
 * see nothing. So this test shows the inner query rewriting successfully at a length the combined
 * query refuses, and asserts the helper answers with the combined boundary.
 */
class SearchWithinCeilingTest {

    @AfterEach
    void restoreBounds() {
        QueryShapeBounds.enableAllForTest();
    }

    private static final String REASON = SearchDiagnosticCodes.QUERY_BOUND_TEXT_SCORING_FILTERED_CAPPED;

    private static ByteBuffersDirectory oneDocument() throws IOException {
        ByteBuffersDirectory dir = new ByteBuffersDirectory();
        try (IndexWriter w = new IndexWriter(dir, new IndexWriterConfig(new StandardAnalyzer()))) {
            Document d = new Document();
            d.add(new TextField("body", "t0 t1 t2", Field.Store.NO));
            d.add(new StringField("scope", "prod", Field.Store.NO));
            d.add(new StringField("path", "src/A.java", Field.Store.NO));
            w.addDocument(d);
        }
        return dir;
    }

    /** {@code k} SHOULD term clauses — the tier's own disjunction. */
    private static Query inner(int k) {
        BooleanQuery.Builder b = new BooleanQuery.Builder();
        for (int i = 0; i < k; i++) {
            b.add(new TermQuery(new Term("body", "t" + i)), BooleanClause.Occur.SHOULD);
        }
        return b.build();
    }

    /**
     * The {@code withFilters} shape: the disjunction as the only MUST, THREE filter clauses beside it.
     *
     * <p>Three, not two, and that number is what makes the oracle pin below discriminating. With two
     * filters the deficit is one: the combined query refuses 1,023 and accepts 1,022, and so does the
     * inner disjunction alone — the two oracles agree on the only length ever probed, and a helper
     * that asked about the inner query would pass. The applied sabotage found exactly that (sabotage
     * b in measurement/sabotages.md). With three, the combined query refuses 1,022 as well; an
     * inner-only oracle accepts it, searches it, and is refused by the engine with nothing to catch it.
     */
    private static Query combined(int k) {
        BooleanQuery.Builder b = new BooleanQuery.Builder();
        b.add(inner(k), BooleanClause.Occur.MUST);
        b.add(new TermQuery(new Term("scope", "prod")), BooleanClause.Occur.FILTER);
        b.add(new TermQuery(new Term("path", "src/A.java")), BooleanClause.Occur.FILTER);
        // A DISTINCT third clause: the engine deduplicates identical filter clauses at rewrite, so a
        // repeated one would count as two filters and the pin would be back to a deficit of one.
        b.add(new TermQuery(new Term("body", "t0")), BooleanClause.Occur.FILTER);
        return b.build();
    }

    private static boolean rewrites(IndexSearcher searcher, Query q) throws IOException {
        try {
            searcher.rewrite(q);
            return true;
        } catch (IndexSearcher.TooManyClauses ex) {
            return false;
        }
    }

    @Test
    void theHelperAnswersWithTheCombinedBoundaryNotTheInnerOne() throws IOException {
        int ceiling = QueryShapeBounds.clauseCeiling();
        int k0 = ceiling - 1; // 1,023: what 385's cap leaves the text tier at
        try (DirectoryReader r = DirectoryReader.open(oneDocument())) {
            IndexSearcher searcher = new IndexSearcher(r);
            // The two oracles disagree at the first PROBED length, which is the whole reason this
            // test exists: 1,022 inner clauses are accepted alone and refused beside three filters.
            assertThat(rewrites(searcher, inner(k0 - 1))).as("inner alone is accepted at 1,022").isTrue();
            assertThat(rewrites(searcher, combined(k0 - 1))).as("combined refuses: 1,022 + 3").isFalse();
            assertThat(rewrites(searcher, combined(k0 - 2))).as("combined accepts: 1,021 + 3").isTrue();

            List<Integer> asked = new ArrayList<>();
            IntFunction<Query> build = k -> {
                asked.add(k);
                return combined(k);
            };
            LuceneArtifactSearch search = new LuceneArtifactSearch();
            LuceneArtifactSearch.BoundedSearch result = search.searchWithinCeiling(searcher, 10, k0, build, REASON);

            assertThat(result.docs()).isNotNull();
            assertThat(result.docs().totalHits.value()).isEqualTo(1);
            assertThat(result.retained()).isEqualTo(k0 - 2);
            // The search as built (k0); the engine asked about k0−1 (refused beside three filters) and
            // k0−2 (accepted); then the tier searched build(k0−2). An inner-only oracle would have
            // stopped at k0−1 and searched it, and the engine would have refused that search.
            assertThat(asked).containsExactly(k0, k0 - 1, k0 - 2, k0 - 2);
            assertThat(search.recordedBoundsForTest()).containsExactly(
                    QueryBound.capped(REASON, k0 - 2, 2));
            search.close();
        }
    }

    @Test
    void anAcceptedSearchIsRunOnceAndRecordsNothing() throws IOException {
        int k0 = QueryShapeBounds.clauseCeiling() - 3; // 1,021 + 3 = the ceiling, accepted
        try (DirectoryReader r = DirectoryReader.open(oneDocument())) {
            IndexSearcher searcher = new IndexSearcher(r);
            List<Integer> asked = new ArrayList<>();
            LuceneArtifactSearch search = new LuceneArtifactSearch();
            LuceneArtifactSearch.BoundedSearch result = search.searchWithinCeiling(searcher, 10, k0, k -> {
                asked.add(k);
                return combined(k);
            }, REASON);
            assertThat(result.docs().totalHits.value()).isEqualTo(1);
            assertThat(result.retained()).isEqualTo(k0);
            assertThat(asked).as("the accepted path is one search and no probe").containsExactly(k0);
            assertThat(search.recordedBoundsForTest()).isEmpty();
            search.close();
        }
    }

    @Test
    void whenNoPrefixIsAcceptedTheTierIsSkippedAndReportedWithoutSearching() throws IOException {
        // FR-012: unreachable through any exposed surface at the default ceiling, so it is built here.
        // Every k ≥ 1 must CONSTRUCT (a construction refusal is 385's, and propagates) and be refused
        // at REWRITE: ceiling − 1 filter clauses beside the MUST fill the parent exactly, and the inner
        // disjunction is made of two-term sub-disjunctions, so the engine's flattening puts 2k ≥ 2
        // clauses beside them — one over the ceiling at k = 1.
        try (DirectoryReader r = DirectoryReader.open(oneDocument())) {
            IndexSearcher searcher = new IndexSearcher(r);
            IntFunction<Query> alwaysRefused = k -> {
                BooleanQuery.Builder innerPairs = new BooleanQuery.Builder();
                for (int i = 0; i < Math.max(1, k); i++) {
                    BooleanQuery.Builder pair = new BooleanQuery.Builder();
                    pair.add(new TermQuery(new Term("body", "t" + (2 * i))), BooleanClause.Occur.SHOULD);
                    pair.add(new TermQuery(new Term("body", "t" + (2 * i + 1))), BooleanClause.Occur.SHOULD);
                    innerPairs.add(pair.build(), BooleanClause.Occur.SHOULD);
                }
                BooleanQuery.Builder b = new BooleanQuery.Builder();
                b.add(innerPairs.build(), BooleanClause.Occur.MUST);
                for (int i = 0; i < QueryShapeBounds.clauseCeiling() - 1; i++) {
                    b.add(new TermQuery(new Term("scope", "f" + i)), BooleanClause.Occur.FILTER);
                }
                return b.build();
            };
            assertThat(rewrites(searcher, alwaysRefused.apply(1))).as("refused at k = 1, at rewrite").isFalse();
            LuceneArtifactSearch search = new LuceneArtifactSearch();
            LuceneArtifactSearch.BoundedSearch result = search.searchWithinCeiling(searcher, 10, 8, alwaysRefused, REASON);
            assertThat(result.docs()).isNull();
            assertThat(result.retained()).isZero();
            assertThat(search.recordedBoundsForTest()).containsExactly(QueryBound.capped(REASON, 0, 8));
            search.close();
        }
    }

    @Test
    void aRefusalWithNoUnitToShortenIsRethrownNotRecorded() throws IOException {
        // k0 = 0: the filters alone exceed the ceiling. No prefix can repair that and no record could
        // describe it (a QueryBound with dropped == 0 is unconstructible), so the refusal propagates.
        // The query must CONSTRUCT under the ceiling and be refused at REWRITE — a construction refusal
        // never enters the catch, and the final review found the first version of this test built one,
        // so the `k0 == 0` guard could be deleted without turning it red. Here: ceiling − 1 filter term
        // clauses plus one FILTER that is itself a boolean of two FILTER terms; the engine inlines
        // required nested clauses at rewrite, and 1,023 + 2 refuses.
        try (DirectoryReader r = DirectoryReader.open(oneDocument())) {
            IndexSearcher searcher = new IndexSearcher(r);
            IntFunction<Query> filtersOnlyRefusedAtRewrite = k -> {
                BooleanQuery.Builder b = new BooleanQuery.Builder();
                for (int i = 0; i < QueryShapeBounds.clauseCeiling() - 1; i++) {
                    b.add(new TermQuery(new Term("scope", "f" + i)), BooleanClause.Occur.FILTER);
                }
                BooleanQuery.Builder nested = new BooleanQuery.Builder();
                nested.add(new TermQuery(new Term("scope", "prod")), BooleanClause.Occur.FILTER);
                nested.add(new TermQuery(new Term("path", "src/A.java")), BooleanClause.Occur.FILTER);
                b.add(nested.build(), BooleanClause.Occur.FILTER);
                return b.build();
            };
            assertThat(filtersOnlyRefusedAtRewrite.apply(0)).as("constructs under the ceiling").isNotNull();
            assertThat(rewrites(searcher, filtersOnlyRefusedAtRewrite.apply(0))).as("refused at rewrite").isFalse();
            LuceneArtifactSearch search = new LuceneArtifactSearch();
            assertThatExceptionOfType(IndexSearcher.TooManyClauses.class).isThrownBy(() ->
                    search.searchWithinCeiling(searcher, 10, 0, filtersOnlyRefusedAtRewrite, REASON));
            assertThat(search.recordedBoundsForTest()).isEmpty();
            search.close();
        }
    }

    @Test
    void withTheBoundDisabledTheHelperRethrowsTheRefusal() throws IOException {
        assertThat(QueryShapeBounds.disableForTest(REASON)).isTrue();
        try (DirectoryReader r = DirectoryReader.open(oneDocument())) {
            IndexSearcher searcher = new IndexSearcher(r);
            LuceneArtifactSearch search = new LuceneArtifactSearch();
            assertThatExceptionOfType(IndexSearcher.TooManyClauses.class).isThrownBy(() ->
                    search.searchWithinCeiling(searcher, 10, QueryShapeBounds.clauseCeiling() - 1,
                            SearchWithinCeilingTest::combined, REASON));
            search.close();
        }
    }
}
