package io.effective.retrieval.index.lucene;

import java.util.Map;
import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.LowerCaseFilter;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.Tokenizer;
import org.apache.lucene.analysis.core.FlattenGraphFilter;
import org.apache.lucene.analysis.miscellaneous.PerFieldAnalyzerWrapper;
import org.apache.lucene.analysis.miscellaneous.RemoveDuplicatesTokenFilter;
import org.apache.lucene.analysis.miscellaneous.WordDelimiterGraphFilter;
import org.apache.lucene.analysis.standard.StandardAnalyzer;
import org.apache.lucene.analysis.standard.StandardTokenizer;

/**
 * Feature 351 (ROADMAP #205): the index-side and query-side analyzers, both derived from ONE
 * {@link TokenizationMode} value.
 *
 * <p><b>Why a per-field wrapper rather than a branch at each call site.</b> FR-015 requires that no
 * code path pick the two sides independently. Making the field routing a property of the analyzer
 * object means a field added later inherits the stock default instead of silently acquiring the new
 * chain — the failure a scattered branch invites.
 *
 * <p><b>{@code searchableText} is deliberately absent from the override map, and that is the single
 * load-bearing design condition of this feature.</b> Feature 314's probe-predicate pushdown
 * ({@code LuceneArtifactSearch#withNonLeadingTokenPresence}) is correct only while the query-time
 * token set and the indexed term set for {@code searchableText} correspond exactly in BOTH
 * directions. Routing that field through the identifier chain would break a shipped theorem, not
 * merely change a ranking. Every keyword field is un-analyzed and therefore untouched by anything
 * here, which is what keeps EXACT / PROBE / CONTENT immune to the documented harm of splitting a
 * query that carries an exact code entity.
 *
 * <p><b>{@code FlattenGraphFilter} is index-side only, and it was measured, not assumed.</b>
 * {@link WordDelimiterGraphFilter} emits a token <em>graph</em> and {@code IndexWriter} does not
 * accept one, so the flatten stays. On the thirteen inputs in
 * {@code specs/351-identifier-aware-tokenization/contracts/analyzer-chain.md} the flattened and
 * unflattened streams proved <em>byte-identical</em> — term, position and position length — because
 * with {@code PRESERVE_ORIGINAL} and no {@code CATENATE_*} the only side path is the original
 * itself. That equality is a property of THESE flags, not a guarantee, which is why the filter is
 * retained and why no test may assert that it changes the token list.
 */
final class IdentifierAnalyzers {

    /**
     * The shipped flag set. {@code PRESERVE_ORIGINAL} is not optional: whole+parts beat parts-only in
     * 4 of 4 languages measured (0.563 vs 0.469), so dropping the undivided identifier would trade a
     * working lookup for a new one rather than adding one. No {@code CATENATE_*}: a recombination of
     * adjacent parts is a term no query reaches (FR-002).
     */
    static final int WORD_DELIMITER_FLAGS =
            WordDelimiterGraphFilter.GENERATE_WORD_PARTS
                    | WordDelimiterGraphFilter.GENERATE_NUMBER_PARTS
                    | WordDelimiterGraphFilter.SPLIT_ON_CASE_CHANGE
                    | WordDelimiterGraphFilter.SPLIT_ON_NUMERICS
                    | WordDelimiterGraphFilter.PRESERVE_ORIGINAL;

    /**
     * The ONLY fields the identifier chain is routed to, and the single source the wrapper's override
     * map is built from. Package-private so {@code AnalyzerRoutingTest} asserts the routing directly
     * rather than inferring it from behaviour — a fourth field quietly added to the map would
     * otherwise fail nothing.
     *
     * <p>{@code searchableText} must never appear here. See the class javadoc.
     */
    static final java.util.Set<String> IDENTIFIER_CHAIN_FIELDS = java.util.Set.of(
            LuceneIndexSchema.HEADING_TEXT,
            LuceneIndexSchema.BODY_TEXT,
            LuceneIndexSchema.CODE_REFS_TEXT);

    private IdentifierAnalyzers() {
    }

    /**
     * The analyzer the {@code IndexWriter} is configured with. Under {@link TokenizationMode#LEGACY}
     * this is a bare {@link StandardAnalyzer}, so the wrapper collapses to exactly the pre-351
     * behaviour and FR-020's legacy identity holds by construction rather than by inspection.
     */
    static Analyzer forIndexing(TokenizationMode mode) {
        return wrap(mode, true);
    }

    /** The analyzer query text is tokenized with. Same chain, minus the graph flatten (FR-003). */
    static Analyzer forQuerying(TokenizationMode mode) {
        return wrap(mode, false);
    }

    private static Analyzer wrap(TokenizationMode mode, boolean flatten) {
        StandardAnalyzer stock = new StandardAnalyzer();
        if (mode == TokenizationMode.LEGACY) {
            return stock;
        }
        Analyzer chain = identifierChain(flatten);
        // Built FROM identifierChainFields() rather than beside it: a second literal list of the same
        // three fields is a list that can drift from the one the routing test asserts.
        Map<String, Analyzer> overrides = new java.util.LinkedHashMap<>();
        for (String field : IDENTIFIER_CHAIN_FIELDS) {
            overrides.put(field, chain);
        }
        return new PerFieldAnalyzerWrapper(stock, overrides);
    }

    /**
     * The chain itself. {@link RemoveDuplicatesTokenFilter} sits AFTER {@link LowerCaseFilter} so it
     * dedupes the final form, and it removes duplicates only at the SAME position — a token repeated
     * at a later position keeps its term frequency, which is what BM25 saturation expects.
     */
    private static Analyzer identifierChain(boolean flatten) {
        return new Analyzer() {
            @Override
            protected TokenStreamComponents createComponents(String fieldName) {
                Tokenizer source = new StandardTokenizer();
                TokenStream stream = new WordDelimiterGraphFilter(source, WORD_DELIMITER_FLAGS, null);
                if (flatten) {
                    stream = new FlattenGraphFilter(stream);
                }
                stream = new LowerCaseFilter(stream);
                stream = new RemoveDuplicatesTokenFilter(stream);
                return new TokenStreamComponents(source, stream);
            }
        };
    }

}
