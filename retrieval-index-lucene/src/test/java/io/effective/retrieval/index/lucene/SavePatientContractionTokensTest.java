package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.analysis.tokenattributes.PositionIncrementAttribute;
import org.apache.lucene.analysis.tokenattributes.PositionLengthAttribute;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.BoostQuery;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.TermQuery;
import org.junit.jupiter.api.Test;

/**
 * Feature 366, Phase 4 (T047–T052) — the T-B probe: what each mode ISSUES for
 * {@code savePatient callers}, what query that becomes, and what the two analyzer sides do to the
 * seven identifiers the four probe rows turn on.
 *
 * <p><b>Why this class lives here and not in {@code retrieval-core-runtime}.</b>
 * {@link LuceneArtifactSearch#issuedBm25Tokens} and {@link LuceneArtifactSearch#buildBm25FieldQuery}
 * are package-private in {@code retrieval-index-lucene}. The pre-impl critique fold moved A3's
 * structural walk here for that reason (FR-038): Phase 5 lives in {@code retrieval-core-runtime},
 * which depends on this module and is never depended on by it, so the walk was unexecutable where
 * the plan first put it. Citing the spec's re-verified prior instead of executing it is
 * {@code assumption-proxied:A3}.
 *
 * <p><b>The issued token sets are compared as SETS, in both directions, and their ORDER is never
 * asserted</b> (FR-041, pre-impl fold). FR-003, A2 and R4 are set equality. Under
 * {@link TokenizationMode#LEGACY} the issued list is the StandardAnalyzer tokens followed by
 * {@link CamelCaseTokenExpander#expandQuery}'s expansion, which prepends the whole lowercased word
 * before its constituents ({@code CamelCaseTokenExpander.java:62-69}, {@code :102-109}), so the
 * identifier chain need not emit the same SEQUENCE even when it emits the same members. An order
 * assertion would either fail Phase 4 on a difference A2 does not care about, or keep H4 alive on a
 * mere permutation — and R4 exists precisely so the roadmap row's own hypothesis dies by
 * observation rather than by argument. The ordered sequences are published into
 * {@code evidence/tokens.json} as recorded data that no assertion in this file reads.
 *
 * <p><b>The stream expectations are MEASUREMENTS pinned as a regression, not predictions.</b> They
 * are what Lucene 10.4.0's chain actually emitted through the production
 * {@link IdentifierAnalyzers#forIndexing}/{@link IdentifierAnalyzers#forQuerying} at this HEAD, and
 * they are asserted on term, resolved position AND position length (TQ-003) because the position
 * layout is the property a term-only check is blind to. Feature 351's thirteen-input byte-identity
 * result is carried as context and explicitly NOT extended to these seven inputs — they are
 * measured here.
 *
 * <p><b>No tracked file is written.</b> The canonical record is rendered here and written to
 * {@code target/366-tokens.json}; if {@code evidence/tokens.json} is present it is asserted
 * BYTE-IDENTICAL to that render, so the committed evidence is gated by the build instead of being
 * trusted.
 */
class SavePatientContractionTokensTest {

    private static final String QUERY = "savePatient callers";

    /** The seven identifiers FR-004 names: the four rows' subjects plus the three moat-09 survivors' stems. */
    private static final List<String> INPUTS = List.of(
            "savePatient", "savePatientIdentifier", "mergePatients", "PatientServiceImpl",
            "getCohortService", "getAllergyId", "getRole");

    /** One emitted token: term, resolved absolute position, position length. All three are asserted. */
    private record Tok(String term, int position, int length) {
        @Override
        public String toString() {
            return term + "(p" + position + ",len" + length + ")";
        }
    }

    // ------------------------------------------------------------------
    // Production derivations — never re-derived in this file
    // ------------------------------------------------------------------

    private static List<String> issued(TokenizationMode mode) throws IOException {
        return List.copyOf(TokenizationFixtures.searcherFor(mode).issuedBm25Tokens(QUERY));
    }

    private static List<Tok> stream(Analyzer analyzer, String text) throws IOException {
        List<Tok> out = new ArrayList<>();
        try (TokenStream s = analyzer.tokenStream(LuceneIndexSchema.BODY_TEXT, new StringReader(text))) {
            CharTermAttribute term = s.addAttribute(CharTermAttribute.class);
            PositionIncrementAttribute increment = s.addAttribute(PositionIncrementAttribute.class);
            PositionLengthAttribute length = s.addAttribute(PositionLengthAttribute.class);
            s.reset();
            int position = -1;
            while (s.incrementToken()) {
                position += increment.getPositionIncrement();
                out.add(new Tok(term.toString(), position, length.getPositionLength()));
            }
            s.end();
        }
        return out;
    }

    private static List<Tok> indexSide(TokenizationMode mode, String text) throws IOException {
        return stream(IdentifierAnalyzers.forIndexing(mode), text);
    }

    private static List<Tok> querySide(TokenizationMode mode, String text) throws IOException {
        return stream(IdentifierAnalyzers.forQuerying(mode), text);
    }

    private static Tok t(String term, int position, int length) {
        return new Tok(term, position, length);
    }

    private static Tok whole(String term) {
        return new Tok(term, 0, 1);
    }

    // ------------------------------------------------------------------
    // T048 / FR-003 / A2 / R4 — the issued sets, as SETS
    // ------------------------------------------------------------------

    @Test
    void theTwoModesIssueTheSameBm25TokenSetForSavePatientCallers() throws IOException {
        Set<String> legacy = new LinkedHashSet<>(issued(TokenizationMode.LEGACY));
        Set<String> identifierAware = new LinkedHashSet<>(issued(TokenizationMode.IDENTIFIER_AWARE));

        assertThat(legacy)
                .as("FR-003/A2/R4: set equality in BOTH directions. Order is deliberately not read")
                .containsExactlyInAnyOrderElementsOf(identifierAware);
        assertThat(identifierAware).containsExactlyInAnyOrderElementsOf(legacy);
    }

    @Test
    void theIssuedSetIsExactlyTheseFourTokensInBothModes() throws IOException {
        for (TokenizationMode mode : TokenizationMode.values()) {
            assertThat(new LinkedHashSet<>(issued(mode)))
                    .as("the exact issued set for '%s' under %s — 'the same as the other mode' is "
                            + "not an assertion (TQ-004)", QUERY, mode)
                    .containsExactlyInAnyOrder("savepatient", "save", "patient", "callers");
        }
    }

    // ------------------------------------------------------------------
    // T048b / A3 — the structural walk of the EXECUTED query, in both modes
    // ------------------------------------------------------------------

    @Test
    void theExecutedBm25QueryIsAPureDisjunctionOverTheIssuedTokensInBothModes() throws IOException {
        for (TokenizationMode mode : TokenizationMode.values()) {
            List<String> tokens = issued(mode);
            BooleanQuery executed =
                    LuceneArtifactSearch.buildBm25FieldQuery(tokens, SearchSettings.FieldWeights.DEFAULT);

            assertThat(executed.clauses())
                    .as("%s: one clause per issued token per weighted field (4 x 3)", mode)
                    .hasSize(tokens.size() * 3)
                    .hasSize(12);

            assertThat(executed.getMinimumNumberShouldMatch())
                    .as("%s: A3 — no setMinimumNumberShouldMatch; every clause is optional", mode)
                    .isZero();

            Set<String> fields = new LinkedHashSet<>();
            Set<String> terms = new LinkedHashSet<>();
            for (BooleanClause clause : executed.clauses()) {
                assertThat(clause.occur())
                        .as("%s: A3 — every clause must be SHOULD; a MUST would make the query a "
                                + "conjunction and change which documents match at all", mode)
                        .isEqualTo(BooleanClause.Occur.SHOULD);
                assertThat(clause.query())
                        .as("%s: A3 — every clause is a boosted TERM query; a phrase, span or graph "
                                + "query would make matching positional", mode)
                        .isInstanceOf(BoostQuery.class);
                Query inner = ((BoostQuery) clause.query()).getQuery();
                assertThat(inner).isInstanceOf(TermQuery.class);
                Term term = ((TermQuery) inner).getTerm();
                fields.add(term.field());
                terms.add(term.text());
            }

            assertThat(fields)
                    .as("%s: the three weighted analyzed fields, and never searchableText (FR-014)", mode)
                    .containsExactlyInAnyOrder(LuceneIndexSchema.HEADING_TEXT,
                            LuceneIndexSchema.BODY_TEXT, LuceneIndexSchema.CODE_REFS_TEXT);
            assertThat(terms)
                    .as("%s: the clause Term set is exactly the issued token set", mode)
                    .containsExactlyInAnyOrderElementsOf(new LinkedHashSet<>(tokens));
        }
    }

    // ------------------------------------------------------------------
    // T049 / FR-004 — the analyzer streams, both sides, both modes, all three attributes
    // ------------------------------------------------------------------

    @Test
    void legacyEmitsExactlyOneUndividedTokenPerIdentifierOnBothSides() throws IOException {
        assertThat(indexSide(TokenizationMode.LEGACY, "savePatient")).containsExactly(whole("savepatient"));
        assertThat(querySide(TokenizationMode.LEGACY, "savePatient")).containsExactly(whole("savepatient"));
        assertThat(indexSide(TokenizationMode.LEGACY, "savePatientIdentifier"))
                .containsExactly(whole("savepatientidentifier"));
        assertThat(querySide(TokenizationMode.LEGACY, "savePatientIdentifier"))
                .containsExactly(whole("savepatientidentifier"));
        assertThat(indexSide(TokenizationMode.LEGACY, "mergePatients")).containsExactly(whole("mergepatients"));
        assertThat(querySide(TokenizationMode.LEGACY, "mergePatients")).containsExactly(whole("mergepatients"));
        assertThat(indexSide(TokenizationMode.LEGACY, "PatientServiceImpl"))
                .containsExactly(whole("patientserviceimpl"));
        assertThat(querySide(TokenizationMode.LEGACY, "PatientServiceImpl"))
                .containsExactly(whole("patientserviceimpl"));
        assertThat(indexSide(TokenizationMode.LEGACY, "getCohortService"))
                .containsExactly(whole("getcohortservice"));
        assertThat(querySide(TokenizationMode.LEGACY, "getCohortService"))
                .containsExactly(whole("getcohortservice"));
        assertThat(indexSide(TokenizationMode.LEGACY, "getAllergyId")).containsExactly(whole("getallergyid"));
        assertThat(querySide(TokenizationMode.LEGACY, "getAllergyId")).containsExactly(whole("getallergyid"));
        assertThat(indexSide(TokenizationMode.LEGACY, "getRole")).containsExactly(whole("getrole"));
        assertThat(querySide(TokenizationMode.LEGACY, "getRole")).containsExactly(whole("getrole"));
    }

    @Test
    void identifierAwareEmitsTheUndividedOriginalAtPositionZeroPlusItsParts() throws IOException {
        TokenizationMode m = TokenizationMode.IDENTIFIER_AWARE;

        assertThat(indexSide(m, "savePatient")).containsExactly(
                t("savepatient", 0, 2), t("save", 0, 1), t("patient", 1, 1));
        assertThat(indexSide(m, "savePatientIdentifier")).containsExactly(
                t("savepatientidentifier", 0, 3), t("save", 0, 1), t("patient", 1, 1),
                t("identifier", 2, 1));
        assertThat(indexSide(m, "mergePatients")).containsExactly(
                t("mergepatients", 0, 2), t("merge", 0, 1), t("patients", 1, 1));
        assertThat(indexSide(m, "PatientServiceImpl")).containsExactly(
                t("patientserviceimpl", 0, 3), t("patient", 0, 1), t("service", 1, 1), t("impl", 2, 1));
        assertThat(indexSide(m, "getCohortService")).containsExactly(
                t("getcohortservice", 0, 3), t("get", 0, 1), t("cohort", 1, 1), t("service", 2, 1));
        assertThat(indexSide(m, "getAllergyId")).containsExactly(
                t("getallergyid", 0, 3), t("get", 0, 1), t("allergy", 1, 1), t("id", 2, 1));
        assertThat(indexSide(m, "getRole")).containsExactly(
                t("getrole", 0, 2), t("get", 0, 1), t("role", 1, 1));
    }

    @Test
    void theTwoAnalyzerSidesAgreeOnAllThreeAttributesForEveryInputInBothModes() throws IOException {
        for (TokenizationMode mode : TokenizationMode.values()) {
            for (String input : INPUTS) {
                assertThat(querySide(mode, input))
                        .as("A4 for '%s' under %s: the graph FLATTEN must be term-, position- AND "
                                + "position-length-neutral for this input. 351's thirteen-input "
                                + "result is carried as context and is NOT what is asserted here",
                                input, mode)
                        .containsExactlyElementsOf(indexSide(mode, input));
            }
        }
    }

    @Test
    void theIdentifierAwareStreamIsAStrictSupersetOfTheLegacyStreamForEveryInput() throws IOException {
        for (String input : INPUTS) {
            Set<String> legacy = terms(indexSide(TokenizationMode.LEGACY, input));
            Set<String> identifierAware = terms(indexSide(TokenizationMode.IDENTIFIER_AWARE, input));
            assertThat(identifierAware)
                    .as("A1 for '%s': the identifier-aware term set on an analyzed field contains "
                            + "every legacy term and strictly more", input)
                    .containsAll(legacy)
                    .hasSizeGreaterThan(legacy.size());
        }
    }

    private static Set<String> terms(List<Tok> stream) {
        Set<String> out = new LinkedHashSet<>();
        for (Tok tok : stream) {
            out.add(tok.term());
        }
        return out;
    }

    // ------------------------------------------------------------------
    // The published record — rendered here, gated by the build
    // ------------------------------------------------------------------

    @Test
    void theCommittedTokensRecordIsByteIdenticalToTheProductionDerivation() throws IOException {
        String json = render();
        Path out = Path.of("target", "366-tokens.json");
        Files.createDirectories(out.getParent());
        Files.writeString(out, json);

        try (InputStream committed = getClass().getResourceAsStream("/fixtures/contraction-tokens.json")) {
            assertThat(committed).as("the recorded token fixture must exist on the test classpath").isNotNull();
            assertThat(committed.readAllBytes())
                    .as("the recorded fixture must be byte-identical to the production derivation; "
                            + "inspect %s when intentionally updating it", out.toAbsolutePath())
                    .isEqualTo(json.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static String render() throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append("{\n  \"schema\": \"er.366-tokens/1\",\n  \"tier\": \"T-B\",\n");
        sb.append("  \"producedBy\": \"retrieval-index-lucene/src/test/java/io/effective/retrieval/"
                + "index/lucene/SavePatientContractionTokensTest.java\",\n");
        sb.append("  \"note\": \"Every value below is the PRODUCTION derivation — "
                + "LuceneArtifactSearch.issuedBm25Tokens (:1941-1965), "
                + "LuceneArtifactSearch.buildBm25FieldQuery (:2013-2031), "
                + "IdentifierAnalyzers.forIndexing (:78-80) and forQuerying (:83-85) — never a "
                + "re-derivation in the test. `sequence` is recorded data that NO assertion reads "
                + "(FR-041); `set` is what A2, R4 and FR-003 are about.\",\n");
        sb.append("  \"query\": \"").append(QUERY).append("\",\n");
        sb.append("  \"issued\": {\n");
        sb.append(issuedJson("legacy", TokenizationMode.LEGACY)).append(",\n");
        sb.append(issuedJson("identifier-aware", TokenizationMode.IDENTIFIER_AWARE)).append("\n");
        sb.append("  },\n");
        sb.append("  \"executedQuery\": {\n");
        sb.append(queryShapeJson("legacy", TokenizationMode.LEGACY)).append(",\n");
        sb.append(queryShapeJson("identifier-aware", TokenizationMode.IDENTIFIER_AWARE)).append("\n");
        sb.append("  },\n");
        sb.append("  \"streams\": [\n");
        List<String> entries = new ArrayList<>();
        for (TokenizationMode mode : TokenizationMode.values()) {
            for (String input : INPUTS) {
                entries.add(streamJson(input, "index", mode, indexSide(mode, input)));
                entries.add(streamJson(input, "query", mode, querySide(mode, input)));
            }
        }
        sb.append(String.join(",\n", entries)).append("\n  ]\n}\n");
        return sb.toString();
    }

    private static String issuedJson(String label, TokenizationMode mode) throws IOException {
        List<String> tokens = issued(mode);
        List<String> sorted = new ArrayList<>(new LinkedHashSet<>(tokens));
        sorted.sort(String::compareTo);
        return "    \"" + label + "\": {\n"
                + "      \"set\": [" + quoted(sorted) + "],\n"
                + "      \"sequence\": [" + quoted(tokens) + "]\n"
                + "    }";
    }

    private static String queryShapeJson(String label, TokenizationMode mode) throws IOException {
        BooleanQuery executed =
                LuceneArtifactSearch.buildBm25FieldQuery(issued(mode), SearchSettings.FieldWeights.DEFAULT);
        Set<String> occurs = new LinkedHashSet<>();
        Set<String> fields = new LinkedHashSet<>();
        Set<String> classes = new LinkedHashSet<>();
        for (BooleanClause clause : executed.clauses()) {
            occurs.add(clause.occur().name());
            Query inner = ((BoostQuery) clause.query()).getQuery();
            classes.add(inner.getClass().getSimpleName());
            fields.add(((TermQuery) inner).getTerm().field());
        }
        List<String> sortedFields = new ArrayList<>(fields);
        sortedFields.sort(String::compareTo);
        return "    \"" + label + "\": {\n"
                + "      \"clauseCount\": " + executed.clauses().size() + ",\n"
                + "      \"occurs\": [" + quoted(new ArrayList<>(occurs)) + "],\n"
                + "      \"minimumNumberShouldMatch\": " + executed.getMinimumNumberShouldMatch() + ",\n"
                + "      \"clauseQueryClasses\": [" + quoted(new ArrayList<>(classes)) + "],\n"
                + "      \"fields\": [" + quoted(sortedFields) + "]\n"
                + "    }";
    }

    private static String streamJson(String input, String side, TokenizationMode mode, List<Tok> toks) {
        List<String> parts = new ArrayList<>();
        for (Tok tok : toks) {
            parts.add("{\"term\": \"" + tok.term() + "\", \"position\": " + tok.position()
                    + ", \"positionLength\": " + tok.length() + "}");
        }
        return "    {\"input\": \"" + input + "\", \"side\": \"" + side + "\", \"mode\": \""
                + mode.wireValue() + "\", \"terms\": [" + String.join(", ", parts) + "]}";
    }

    private static String quoted(List<String> values) {
        List<String> out = new ArrayList<>();
        for (String value : values) {
            out.add("\"" + value + "\"");
        }
        return String.join(", ", out);
    }
}
