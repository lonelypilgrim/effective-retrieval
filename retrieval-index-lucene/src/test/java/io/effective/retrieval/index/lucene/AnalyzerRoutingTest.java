package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.junit.jupiter.api.Test;

/**
 * Feature 351 (FR-004/FR-005/FR-006, T012): the identifier chain is routed to EXACTLY the three
 * weighted BM25F fields and to nothing else.
 *
 * <p>This is a structural test on purpose. A behavioural test would pass just as happily if a fourth
 * field were quietly added to the override map — nothing would fail, and the containment that makes
 * this whole feature safe would erode without a signal. Above all, {@code searchableText} must stay on
 * stock analysis in BOTH directions: feature 314's probe-predicate pushdown is correct only while the
 * query-time token set and the indexed term set for that field correspond exactly, and routing it
 * through the chain would break a shipped theorem rather than merely change a ranking.
 */
class AnalyzerRoutingTest {

    private static List<String> terms(Analyzer analyzer, String field, String text) throws IOException {
        List<String> tokens = new ArrayList<>();
        try (TokenStream stream = analyzer.tokenStream(field, new StringReader(text))) {
            CharTermAttribute term = stream.addAttribute(CharTermAttribute.class);
            stream.reset();
            while (stream.incrementToken()) {
                tokens.add(term.toString());
            }
            stream.end();
        }
        return tokens;
    }

    /** The routing set itself — the single source the wrapper's override map is built from. */
    @Test
    void theIdentifierChainIsRoutedToExactlyTheThreeWeightedFields() {
        assertThat(IdentifierAnalyzers.IDENTIFIER_CHAIN_FIELDS).containsExactlyInAnyOrder(
                LuceneIndexSchema.HEADING_TEXT,
                LuceneIndexSchema.BODY_TEXT,
                LuceneIndexSchema.CODE_REFS_TEXT);
    }

    /**
     * Stated separately from the positive assertion above, because this is the one that matters: it
     * fails the instant someone adds {@code searchableText} to the map, whatever else they changed.
     */
    @Test
    void searchableTextIsNeverRoutedToTheIdentifierChain() {
        assertThat(IdentifierAnalyzers.IDENTIFIER_CHAIN_FIELDS)
                .doesNotContain(LuceneIndexSchema.SEARCHABLE_TEXT);
    }

    @Test
    void eachWeightedFieldSplitsAnIdentifierInIdentifierAwareMode() throws IOException {
        Analyzer index = IdentifierAnalyzers.forIndexing(TokenizationMode.IDENTIFIER_AWARE);
        Analyzer query = IdentifierAnalyzers.forQuerying(TokenizationMode.IDENTIFIER_AWARE);
        for (String field : IdentifierAnalyzers.IDENTIFIER_CHAIN_FIELDS) {
            assertThat(terms(index, field, "ContainerSearchService"))
                    .as("index-side %s", field)
                    .containsExactly("containersearchservice", "container", "search", "service");
            assertThat(terms(query, field, "ContainerSearchService"))
                    .as("query-side %s", field)
                    .containsExactly("containersearchservice", "container", "search", "service");
        }
    }

    /**
     * The load-bearing one. If this ever goes red, {@code ProbePredicatePushdownTest}'s equivalence is
     * no longer a theorem and the multi-token probe silently starts filtering on terms the index does
     * not hold.
     */
    @Test
    void searchableTextKeepsStockAnalysisOnBothSidesInIdentifierAwareMode() throws IOException {
        Analyzer index = IdentifierAnalyzers.forIndexing(TokenizationMode.IDENTIFIER_AWARE);
        Analyzer query = IdentifierAnalyzers.forQuerying(TokenizationMode.IDENTIFIER_AWARE);

        assertThat(terms(index, LuceneIndexSchema.SEARCHABLE_TEXT, "ContainerSearchService"))
                .containsExactly("containersearchservice");
        assertThat(terms(query, LuceneIndexSchema.SEARCHABLE_TEXT, "ContainerSearchService"))
                .containsExactly("containersearchservice");
    }

    /**
     * Any field NOT in the override map falls to the stock default. Asserted on a representative
     * keyword-backed field name and on a name no schema uses, so the default is shown to be a
     * fallback rather than an enumeration someone has to remember to extend.
     */
    @Test
    void anyOtherFieldFallsToTheStockDefaultAnalyzer() throws IOException {
        Analyzer index = IdentifierAnalyzers.forIndexing(TokenizationMode.IDENTIFIER_AWARE);

        assertThat(terms(index, LuceneIndexSchema.NAME_NORMALIZED, "ContainerSearchService"))
                .containsExactly("containersearchservice");
        assertThat(terms(index, LuceneIndexSchema.CONTENT_TOKEN_NORMALIZED, "ContainerSearchService"))
                .containsExactly("containersearchservice");
        assertThat(terms(index, "a.field.no.schema.declares", "ContainerSearchService"))
                .containsExactly("containersearchservice");
    }

    /**
     * Under {@code LEGACY} the routing is inert on every field — which is what makes FR-020's legacy
     * identity hold by construction rather than by inspection.
     */
    @Test
    void legacyModeSplitsNothingOnAnyField() throws IOException {
        Analyzer index = IdentifierAnalyzers.forIndexing(TokenizationMode.LEGACY);
        Analyzer query = IdentifierAnalyzers.forQuerying(TokenizationMode.LEGACY);

        for (String field : List.of(LuceneIndexSchema.HEADING_TEXT, LuceneIndexSchema.BODY_TEXT,
                LuceneIndexSchema.CODE_REFS_TEXT, LuceneIndexSchema.SEARCHABLE_TEXT)) {
            assertThat(terms(index, field, "ContainerSearchService"))
                    .as("legacy index-side %s", field)
                    .containsExactly("containersearchservice");
            assertThat(terms(query, field, "ContainerSearchService"))
                    .as("legacy query-side %s", field)
                    .containsExactly("containersearchservice");
        }
    }
}
