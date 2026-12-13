package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.BoostQuery;
import org.apache.lucene.search.PhraseQuery;
import org.apache.lucene.search.Query;
import org.junit.jupiter.api.Test;

/**
 * Feature 351 (FR-024, T034): the BM25 tier constructs no {@link PhraseQuery}, in either mode.
 *
 * <p>This is a claim about query SHAPE, and no term-set or result-count assertion can see it. It is
 * asserted because the feature has exactly one known bounded regression and this is what makes it
 * unreachable: with {@code preserveOriginal} an undivided identifier occupies position 0 with length
 * n, so a following word lands at position n rather than 1, and a phrase beginning with an unsplit
 * identifier would match nothing. Measured on Lucene directly: {@code container} → 2 hits,
 * {@code "service handles"} → 1 hit, {@code "containersearchservice handles"} → <b>0</b>.
 *
 * <p>ER never builds one — verified at this HEAD by grep across the whole repository, production and
 * test — so no shipped path can exhibit it. That fact is the reason the regression is acceptable, and
 * a reason a feature relies on should be pinned rather than re-verified by hand each time.
 */
class Bm25QueryShapeTest {

    /** Every node in the query tree, so a phrase nested under a boost or a boolean cannot hide. */
    private static List<Query> flatten(Query root) {
        List<Query> all = new ArrayList<>();
        Deque<Query> pending = new ArrayDeque<>();
        pending.push(root);
        while (!pending.isEmpty()) {
            Query current = pending.pop();
            all.add(current);
            if (current instanceof BoostQuery boost) {
                pending.push(boost.getQuery());
            } else if (current instanceof BooleanQuery bool) {
                for (BooleanClause clause : bool.clauses()) {
                    pending.push(clause.query());
                }
            }
        }
        return all;
    }

    @Test
    void theWeightedBm25QueryContainsNoPhraseQueryNode() {
        for (List<String> tokens : List.of(
                List.of("containersearchservice", "container", "search", "service"),
                List.of("transfer.execution.enabled", "transfer", "execution", "enabled"),
                List.of("single"))) {
            BooleanQuery query = LuceneArtifactSearch.buildBm25FieldQuery(
                    tokens, SearchSettings.FieldWeights.DEFAULT);

            assertThat(flatten(query))
                    .as("BM25 query shape for %s", tokens)
                    .noneMatch(PhraseQuery.class::isInstance);
        }
    }

    /**
     * The positive half: the tree is exactly boosted term clauses, all SHOULD. Stated so the negative
     * assertion above cannot be satisfied by an empty or degenerate query — a tree with no nodes also
     * contains no {@code PhraseQuery}.
     */
    @Test
    void theWeightedBm25QueryIsOnlyBoostedTermClausesAcrossTheThreeWeightedFields() {
        BooleanQuery query = LuceneArtifactSearch.buildBm25FieldQuery(
                List.of("container", "search"), SearchSettings.FieldWeights.DEFAULT);

        assertThat(query.clauses()).hasSize(6);
        for (BooleanClause clause : query.clauses()) {
            assertThat(clause.occur()).isEqualTo(BooleanClause.Occur.SHOULD);
            assertThat(clause.query()).isInstanceOf(BoostQuery.class);
            assertThat(((BoostQuery) clause.query()).getQuery())
                    .isInstanceOf(org.apache.lucene.search.TermQuery.class);
        }
    }
}
