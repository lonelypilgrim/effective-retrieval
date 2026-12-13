package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.analysis.tokenattributes.PositionIncrementAttribute;
import org.apache.lucene.analysis.tokenattributes.PositionLengthAttribute;
import org.junit.jupiter.api.Test;

/**
 * Feature 351 (FR-001..FR-008, T010): the exact token streams of the identifier-aware chain.
 *
 * <p>Assertions pin the term, its resolved POSITION and its POSITION LENGTH — not just the term list.
 * The position layout is what produces the feature's one known bounded regression (an undivided
 * identifier occupies position 0 with length n, so a following word lands at n rather than 1), so a
 * test that checked only the terms would be blind to the property most likely to surprise a reader.
 *
 * <p>Expected values come from {@code contracts/analyzer-chain.md}, which records what Lucene 10.4.0
 * actually did in {@code evidence/TokProbe.java} — an independent program that imports no ER class.
 */
class IdentifierAnalyzersTest {

    /** One emitted token: term, resolved absolute position, position length. */
    private record Tok(String term, int position, int length) {
        @Override
        public String toString() {
            return term + "(p" + position + ",len" + length + ")";
        }
    }

    private static List<Tok> analyze(Analyzer analyzer, String field, String text) throws IOException {
        List<Tok> tokens = new ArrayList<>();
        try (TokenStream stream = analyzer.tokenStream(field, new StringReader(text))) {
            CharTermAttribute term = stream.addAttribute(CharTermAttribute.class);
            PositionIncrementAttribute increment = stream.addAttribute(PositionIncrementAttribute.class);
            PositionLengthAttribute length = stream.addAttribute(PositionLengthAttribute.class);
            stream.reset();
            int position = -1;
            while (stream.incrementToken()) {
                position += increment.getPositionIncrement();
                tokens.add(new Tok(term.toString(), position, length.getPositionLength()));
            }
            stream.end();
        }
        return tokens;
    }

    private static List<Tok> indexed(String text) throws IOException {
        return analyze(IdentifierAnalyzers.forIndexing(TokenizationMode.IDENTIFIER_AWARE),
                LuceneIndexSchema.BODY_TEXT, text);
    }

    private static Tok tok(String term, int position, int length) {
        return new Tok(term, position, length);
    }

    /**
     * The whole point of the feature: a camelCase identifier yields its parts AND survives undivided.
     * {@code PRESERVE_ORIGINAL} is not decoration — whole+parts beat parts-only in 4 of 4 languages
     * measured (0.563 vs 0.469), so dropping the original would trade one working lookup for another
     * rather than adding one.
     */
    @Test
    void camelCaseYieldsTheUndividedOriginalAtLengthThreeAndItsThreeParts() throws IOException {
        assertThat(indexed("ContainerSearchService")).containsExactly(
                tok("containersearchservice", 0, 3),
                tok("container", 0, 1),
                tok("search", 1, 1),
                tok("service", 2, 1));
    }

    /** snake_case: `_` is UAX#29 ExtendNumLet, so stock keeps it whole and only the chain splits it. */
    @Test
    void snakeCaseSplitsAndKeepsTheUndividedOriginal() throws IOException {
        assertThat(indexed("snake_case_name")).containsExactly(
                tok("snake_case_name", 0, 3),
                tok("snake", 0, 1),
                tok("case", 1, 1),
                tok("name", 2, 1));
    }

    /** A dotted FQN: `.` is UAX#29 MidNumLet, so stock keeps `com.example.foo` as one term. */
    @Test
    void dottedQualifiedNameSplitsIntoSegmentsAndKeepsTheOriginal() throws IOException {
        assertThat(indexed("com.example.Foo")).containsExactly(
                tok("com.example.foo", 0, 3),
                tok("com", 0, 1),
                tok("example", 1, 1),
                tok("foo", 2, 1));
    }

    /** SCREAMING_CASE constants — the shape `config.property` keys and SQL-ish constants take. */
    @Test
    void screamingCaseConstantSplitsIntoTwoParts() throws IOException {
        assertThat(indexed("TRANSFER_EXECUTE")).containsExactly(
                tok("transfer_execute", 0, 2),
                tok("transfer", 0, 1),
                tok("execute", 1, 1));
    }

    /** A dotted config key — FR-029 class 3, reported separately in the A/B because it may behave differently. */
    @Test
    void dottedConfigKeySplitsIntoItsSegments() throws IOException {
        assertThat(indexed("transfer.execution.enabled")).containsExactly(
                tok("transfer.execution.enabled", 0, 3),
                tok("transfer", 0, 1),
                tok("execution", 1, 1),
                tok("enabled", 2, 1));
    }

    /**
     * A letter/digit boundary splits in both directions. Pinned because {@code SPLIT_ON_NUMERICS} is a
     * separate flag from {@code SPLIT_ON_CASE_CHANGE} and a future flag edit could drop one silently.
     */
    @Test
    void letterDigitBoundariesSplitInBothDirections() throws IOException {
        assertThat(indexed("Apg42Result")).containsExactly(
                tok("apg42result", 0, 3),
                tok("apg", 0, 1),
                tok("42", 1, 1),
                tok("result", 2, 1));
    }

    /**
     * An acronym run splits ONCE, at the upper-to-upper-lower transition — {@code xmlhttp}, not
     * {@code xml} + {@code http}. This is a {@link org.apache.lucene.analysis.miscellaneous.WordDelimiterGraphFilter}
     * limitation and it is ACCEPTED, not a defect to fix here: correcting it is same-case compound
     * handling, which every published technique scores below 0.40 on. Pinned so the limit is a
     * recorded decision rather than a surprise, and so a future filter swap that "fixes" it announces
     * itself.
     */
    @Test
    void acronymRunSplitsOnceLeavingTheAcronymFusedToTheFollowingWord() throws IOException {
        assertThat(indexed("XMLHttpRequest")).containsExactly(
                tok("xmlhttprequest", 0, 2),
                tok("xmlhttp", 0, 1),
                tok("request", 1, 1));
    }

    /**
     * Four parts, and the position layout that produces the known phrase regression: the original
     * spans positions 0-3, so a following word would land at position 4 rather than 1. No ER query
     * path builds a phrase query ({@code Bm25QueryShapeTest}), which is why the regression is
     * unreachable — but the layout itself is pinned here so the claim rests on a measurement.
     */
    @Test
    void aFourPartIdentifierGivesTheOriginalPositionLengthFour() throws IOException {
        assertThat(indexed("findByUserId")).containsExactly(
                tok("findbyuserid", 0, 4),
                tok("find", 0, 1),
                tok("by", 1, 1),
                tok("user", 2, 1),
                tok("id", 3, 1));
    }

    /**
     * {@code StandardTokenizer} consumes `-` BEFORE the delimiter filter sees the token, so the chain
     * never has the undivided form to preserve and its output equals stock's. Not a bug — it is why
     * this input is one of only three that can discriminate the FR-014 exclusivity rule.
     */
    @Test
    void kebabCaseIsAlreadySplitByTheTokenizerSoNoUndividedOriginalSurvives() throws IOException {
        assertThat(indexed("kebab-case-name")).containsExactly(
                tok("kebab", 0, 1),
                tok("case", 1, 1),
                tok("name", 2, 1));
    }

    /**
     * Same mechanism for `$`: the undivided {@code outer$inner} is lost, and it is lost under the
     * STOCK analyzer too. Pre-existing behaviour, asserted here so it is not read as introduced.
     */
    @Test
    void dollarSeparatedNestedTypeLosesItsOriginalUnderBothAnalyzers() throws IOException {
        assertThat(indexed("Outer$Inner")).containsExactly(
                tok("outer", 0, 1),
                tok("inner", 1, 1));
        assertThat(analyze(IdentifierAnalyzers.forIndexing(TokenizationMode.LEGACY),
                LuceneIndexSchema.BODY_TEXT, "Outer$Inner"))
                .containsExactly(tok("outer", 0, 1), tok("inner", 1, 1));
    }

    /** A word with nothing to split emits exactly one token — no phantom duplicate from preserveOriginal. */
    @Test
    void anUnsplittableWordEmitsExactlyOneToken() throws IOException {
        assertThat(indexed("workspace")).containsExactly(tok("workspace", 0, 1));
    }

    /** Multi-word text is unaffected: the tokenizer already separated the words. */
    @Test
    void alreadySeparatedWordsAreUnchanged() throws IOException {
        assertThat(indexed("container search")).containsExactly(
                tok("container", 0, 1),
                tok("search", 1, 1));
    }

    /**
     * The realistic case: a {@code SearchableText.flatten} line. Five stock terms become fifteen. This
     * is the mechanism behind the feature's reachability claim, and it also shows the predicted
     * precision hazard in one line — {@code java} and {@code method} now appear on every Java artifact.
     */
    @Test
    void aFlattenedSearchableTextLineDecomposesIntoItsIdentifierParts() throws IOException {
        List<String> terms = indexed(
                "java.method:com.acme.Ambiguous#ratio(java.lang.String) java.method ratio")
                .stream().map(Tok::term).toList();
        assertThat(terms).containsExactly(
                "java.method:com.acme.ambiguous", "java", "method", "com", "acme", "ambiguous", "ratio",
                "java.lang.string", "java", "lang", "string",
                "java.method", "java", "method",
                "ratio");
    }

    /**
     * Blank and empty input produce no tokens at all, in either mode — the boundary every analyzer
     * chain gets wrong at least once.
     */
    @Test
    void blankAndEmptyInputProduceNoTokens() throws IOException {
        assertThat(indexed("")).isEmpty();
        assertThat(indexed("   ")).isEmpty();
    }

    /**
     * <b>An equality fixture, deliberately — not a difference fixture.</b> {@code FlattenGraphFilter}
     * is index-side only per FR-003, and it was MEASURED to change nothing for the shipped flag set:
     * with {@code PRESERVE_ORIGINAL} and no {@code CATENATE_*} the only side path is the original
     * itself, which the flatten preserves. The filter is retained because
     * {@code WordDelimiterGraphFilter} emits a token graph and {@code IndexWriter} does not accept
     * one, and because that equality is a property of THESE flags rather than a guarantee.
     *
     * <p>So this test asserts the two chains AGREE. If a future flag edit ({@code CATENATE_WORDS}, a
     * protected-word list) makes them diverge, this fails loudly — which is the whole point. A test
     * asserting the flatten CHANGES the stream would assert something that is currently false.
     */
    @Test
    void indexAndQueryChainsEmitIdenticalStreamsForTheShippedFlagSet() throws IOException {
        Analyzer index = IdentifierAnalyzers.forIndexing(TokenizationMode.IDENTIFIER_AWARE);
        Analyzer query = IdentifierAnalyzers.forQuerying(TokenizationMode.IDENTIFIER_AWARE);
        List<String> probes = List.of(
                "ContainerSearchService", "snake_case_name", "com.example.Foo", "TRANSFER_EXECUTE",
                "transfer.execution.enabled", "XMLHttpRequest", "findByUserId", "kebab-case-name",
                "Outer$Inner", "Apg42Result", "container search", "workspace",
                "java.method:com.acme.Ambiguous#ratio(java.lang.String) java.method ratio");
        for (String probe : probes) {
            assertThat(analyze(query, LuceneIndexSchema.BODY_TEXT, probe))
                    .as("query chain must equal index chain for '%s' under the shipped flag set", probe)
                    .isEqualTo(analyze(index, LuceneIndexSchema.BODY_TEXT, probe));
        }
    }

    /**
     * Under {@code LEGACY} the identifier chain must not fire on ANY field — that is what makes
     * FR-020's legacy identity hold by construction instead of by inspection.
     */
    @Test
    void legacyModeLeavesEveryWeightedFieldOnStockAnalysis() throws IOException {
        Analyzer index = IdentifierAnalyzers.forIndexing(TokenizationMode.LEGACY);
        Analyzer query = IdentifierAnalyzers.forQuerying(TokenizationMode.LEGACY);
        for (String field : IdentifierAnalyzers.IDENTIFIER_CHAIN_FIELDS) {
            assertThat(analyze(index, field, "ContainerSearchService"))
                    .as("legacy index analysis of %s", field)
                    .containsExactly(tok("containersearchservice", 0, 1));
            assertThat(analyze(query, field, "ContainerSearchService"))
                    .as("legacy query analysis of %s", field)
                    .containsExactly(tok("containersearchservice", 0, 1));
        }
    }
}
