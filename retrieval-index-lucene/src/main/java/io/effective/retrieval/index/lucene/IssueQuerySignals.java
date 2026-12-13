package io.effective.retrieval.index.lucene;

import io.effective.retrieval.core.api.model.QueryLiterals;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import org.apache.lucene.document.Document;
import org.apache.lucene.index.StoredFields;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.BoostQuery;
import org.apache.lucene.search.ConstantScoreQuery;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.PhraseQuery;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.ScoreDoc;
import org.apache.lucene.search.TermInSetQuery;
import org.apache.lucene.search.TermQuery;
import org.apache.lucene.search.TopDocs;
import org.apache.lucene.util.BytesRef;

/**
 * Feature 480: two query-time signals for the BM25 phase, measured on bug localization from issue text
 * (feature 479's root cause).
 *
 * <ul>
 *   <li><b>Lead-line weighting (FR-001).</b> On a title-over-body query ({@link QueryLiterals#leadLine}),
 *       every issued token that the lead line also issues has its three field clauses multiplied by
 *       {@link #LEAD_BOOST}. The clause set is unchanged; only boosts move.</li>
 *   <li><b>Rare-literal boost (FR-005).</b> A joiner-shaped literal from the query whose phrase matches at
 *       most {@link #RARE_LITERAL_MAX_DOCS} documents, and which those documents' stored literal content
 *       holds verbatim, adds a constant {@link #LITERAL_FRACTION} of the token search's top score to them.</li>
 * </ul>
 */
final class IssueQuerySignals {

    static final double LEAD_BOOST = QueryLiterals.LEAD_BOOST;
    static final double LITERAL_FRACTION = QueryLiterals.LITERAL_FRACTION;
    static final int RARE_LITERAL_MAX_DOCS = QueryLiterals.RARE_LITERAL_MAX_DOCS;

    private IssueQuerySignals() {
    }

    /** {@code buildBm25FieldQuery} with lead tokens' clauses boosted; same clause set, same order. */
    static BooleanQuery leadWeighted(List<String> issuedTokens, SearchSettings.FieldWeights weights,
            Set<String> leadTokens, double leadBoost) {
        BooleanQuery.Builder text = new BooleanQuery.Builder();
        for (String token : issuedTokens) {
            double m = leadTokens.contains(token) ? leadBoost : 1.0;
            add(text, LuceneIndexSchema.HEADING_TEXT, token, weights.heading() * m);
            add(text, LuceneIndexSchema.BODY_TEXT, token, weights.body() * m);
            add(text, LuceneIndexSchema.CODE_REFS_TEXT, token, weights.codeRefs() * m);
        }
        return text.build();
    }

    private static void add(BooleanQuery.Builder builder, String field, String token, double weight) {
        builder.add(new BoostQuery(new TermQuery(new Term(field, token)), (float) weight), BooleanClause.Occur.SHOULD);
    }

    /** One search, or {@code null} when the engine refused it (385's {@code searchOrNull} in production). */
    @FunctionalInterface
    interface Search {
        TopDocs run(Query query, int n) throws IOException;
    }

    /**
     * The ids of documents that earn the literal boost.
     *
     * @param search runs one nomination; {@code null} means refused, and the candidate is skipped
     * @param analyze the {@code searchableText} (stock) analyzer, as the search uses it
     * @param filtered wraps a query in the BM25 phase's filters, so rarity is counted where the phase searches
     */
    static Set<String> rareLiteralIds(IndexSearcher searcher, Search search, String query,
            Function<String, List<String>> analyze, Function<Query, Query> filtered, int maxDocs) throws IOException {
        Set<String> ids = new LinkedHashSet<>();
        if (maxDocs <= 0) {
            return ids;
        }
        StoredFields stored = null;
        for (String candidate : QueryLiterals.candidates(query, QueryLiterals.MAX_LITERALS)) {
            for (String form : QueryLiterals.forms(candidate)) {
                List<String> terms = analyze.apply(form);
                if (terms.isEmpty()) {
                    continue;
                }
                Query nominate = filtered.apply(terms.size() == 1
                        ? new TermQuery(new Term(LuceneIndexSchema.SEARCHABLE_TEXT, terms.get(0)))
                        : new PhraseQuery(LuceneIndexSchema.SEARCHABLE_TEXT, terms.toArray(String[]::new)));
                // One search at cap + 1 answers both "any?" and "too many?" (no separate count).
                TopDocs docs = search.run(nominate, maxDocs + 1);
                if (docs == null) {
                    break;                 // refused under the caller's filters: this candidate cannot be counted
                }
                int count = docs.scoreDocs.length;
                if (count == 0) {
                    continue;              // a shorter dotted prefix may still occur
                }
                if (count > maxDocs) {
                    // Too common: stop rather than back off. Under StandardTokenizer a shorter prefix need not
                    // match a superset (`org.wildfly.security` is one different term, not a sub-phrase), so
                    // this is the conservative choice, not a proof that no prefix is rare (diff gate r1).
                    break;
                }
                if (stored == null) {
                    stored = searcher.storedFields();
                }
                Set<String> wanted = Set.of(LuceneIndexSchema.ID, LuceneIndexSchema.LITERAL_TEXT);
                for (ScoreDoc hit : docs.scoreDocs) {
                    Document document = stored.document(hit.doc, wanted);
                    if (QueryLiterals.occursVerbatim(document.get(LuceneIndexSchema.LITERAL_TEXT), form)) {
                        ids.add(document.get(LuceneIndexSchema.ID));
                    }
                }
                break;
            }
        }
        return ids;
    }

    /**
     * The boosted search's hits, kept only where the unboosted search returned the document or the document
     * is a literal holder, in the boosted order. The extra {@code |ids|} slots exist for holders; a holder that
     * was already on the unboosted page leaves its slot to an unboosted row that gained nothing, and that row
     * is dropped here, so the admitted set is exactly the unboosted page plus the boosted holders.
     */
    static TopDocs admitted(TopDocs unboosted, TopDocs boosted, Set<String> ids, StoredFields stored)
            throws IOException {
        Set<Integer> before = new java.util.HashSet<>();
        for (ScoreDoc hit : unboosted.scoreDocs) {
            before.add(hit.doc);
        }
        Set<String> wanted = Set.of(LuceneIndexSchema.ID);
        List<ScoreDoc> kept = new ArrayList<>(boosted.scoreDocs.length);
        for (ScoreDoc hit : boosted.scoreDocs) {
            if (before.contains(hit.doc) || ids.contains(stored.document(hit.doc, wanted).get(LuceneIndexSchema.ID))) {
                kept.add(hit);
            }
        }
        return new TopDocs(boosted.totalHits, kept.toArray(ScoreDoc[]::new));
    }

    /** The outer boost: the token query plus one constant-score clause over the kept ids. */
    static Query withLiteralBoost(Query tokenQuery, Set<String> ids, float boost) {
        List<BytesRef> terms = new ArrayList<>(ids.size());
        for (String id : ids) {
            terms.add(new BytesRef(id));
        }
        BooleanQuery.Builder outer = new BooleanQuery.Builder();
        outer.add(tokenQuery, BooleanClause.Occur.SHOULD);
        outer.add(new BoostQuery(new ConstantScoreQuery(new TermInSetQuery(LuceneIndexSchema.ID, terms)), boost),
                BooleanClause.Occur.SHOULD);
        return outer.build();
    }

    /**
     * Rescales {@code scores} in place so the largest is at most 1.0 while (a) every score at or below
     * {@code knee} is unchanged and (b) every score above it stays above it, in the same strict order.
     * Below the knee nothing moves, so a row admitted or refused at {@code knee} (the caller's
     * {@code minScore}) before the boost is admitted or refused the same way after it; above the knee the
     * map is linear onto {@code (knee, 1.0]}. With no score above 1.0 it is the identity.
     */
    static void kneeNormalize(double[] scores, double knee) {
        double top = 0.0;
        for (double score : scores) {
            top = Math.max(top, score);
        }
        if (top <= 1.0) {
            return;
        }
        double k = Math.max(0.0, Math.min(knee, 1.0));
        double scale = (1.0 - k) / (top - k);
        for (int i = 0; i < scores.length; i++) {
            if (scores[i] > k) {
                scores[i] = k + (scores[i] - k) * scale;
            }
        }
    }

}
