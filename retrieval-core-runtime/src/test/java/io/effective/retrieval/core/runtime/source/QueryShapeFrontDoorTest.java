package io.effective.retrieval.core.runtime.source;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Feature 397 contracts C1–C6, C3b and C16 — the classifier, on its own terms.
 *
 * <p>The eight positives and sixteen negatives are the spec's User Story 3 set. They are
 * illustrations; the evidence that nobody chose the inputs is C17's 1,193-query fixture
 * ({@code contracts/decision-fixture.json}), asserted in {@link QueryShapeDecisionFixtureTest}.
 */
class QueryShapeFrontDoorTest {

    private static SourceSearchRequest query(String q) {
        return new SourceSearchRequest(q);
    }

    // --- C1: the positives -----------------------------------------------------------------

    @ParameterizedTest(name = "fires on a composed name: {0}")
    @ValueSource(strings = {
            "PatientService",                 // TypeName, internal Lu->Ll at index 7
            "getPatientById",                 // camelCase hump
            "MAX_RETRY_COUNT",                // underscore
            "org.openmrs.api.PatientService", // qualified: dots
            "Foo#bar",                        // member form
            "Foo$Bar",                        // inner class
            "HTTPServer",                     // acronym run then Ll at index 4
            "termB"})                         // Ll->Lu at index 3
    void firesOnAComposedCodeName(String q) {
        assertThat(QueryShapeFrontDoor.fires(query(q))).isTrue();
    }

    // --- C2: the negatives -----------------------------------------------------------------

    @ParameterizedTest(name = "silent on: {0}")
    @ValueSource(strings = {
            "password",              // no code-shape signal at any recogniser
            "patient",               // same
            "Exception",             // on the reused stoplist AND uncomposed
            "spring.datasource.url", // a config key: no capitalised FQN tail, no hump
            "ab",                    // under the code-point floor
            "\"creator\",",          // outside the name alphabet
            "!(A&&B)",               // outside the name alphabet
            "Abstract",              // flat word wearing a capital -- the class that failed R3
            "HOWEVER",               // no case transition at all
            "DTD",                   // acronym, no transition
            "Condition",             // flat word, transition only at index 0
            "Voidable",              // flat word, transition only at index 0
            "patient banner"})       // whitespace
    void staysSilentOnAQueryThatIsNotAComposedName(String q) {
        assertThat(QueryShapeFrontDoor.fires(query(q))).isFalse();
    }

    @Test
    @DisplayName("C2: a 32 KB paste is not a name")
    void staysSilentOnALargePaste() {
        assertThat(QueryShapeFrontDoor.fires(query("a".repeat(32768)))).isFalse();
    }

    // --- C3b: where a query is rejected, not merely that it is -------------------------------

    /**
     * Four queries that pass BOTH this class's predicates and are turned down by the reused grammar
     * — but by three DIFFERENT parts of it, which is the point.
     *
     * <p>An earlier version of this test named only {@code Test_} and {@code Ab_} and asserted they
     * were witnesses for the stoplist and the minimum term length. **They are not**, and the claims
     * reviewer caught it: Java's {@code \b} is ASCII-{@code \w}, so a letter run terminated by
     * {@code _} has no closing word boundary and NO recogniser produces a candidate at all — neither
     * policy is ever reached. They are word-boundary witnesses. {@code Test.Exception} and
     * {@code Ab.Cd} are the real policy witnesses: the dot closes the boundary, {@code TYPE_NAME}
     * does match, and only the stoplist ({@code test}, {@code exception}) and only
     * {@code MIN_TERM_LENGTH} ({@code Ab}, {@code Cd} are two characters) reject the results.
     */
    @ParameterizedTest(name = "shape and composition pass, the reused grammar rejects: {0}")
    @ValueSource(strings = {
            "Test_",           // no closing word boundary: no candidate is produced at all
            "Ab_",             // the same, and shorter
            "Test.Exception",  // TYPE_NAME matches both; BOTH are on the reused stoplist
            "Ab.Cd"})          // TYPE_NAME matches both; both are under MIN_TERM_LENGTH
    void isRejectedByTheReusedGrammarAloneNotByShapeOrComposition(String q) {
        assertThat(QueryShapeFrontDoor.shapeAndComposition(q))
                .as("shape and composition must both pass, or this is not a witness for FR-003")
                .isTrue();
        assertThat(QueryShapeFrontDoor.fires(query(q))).isFalse();
    }

    // --- C4: code-point bounds ---------------------------------------------------------------

    @Test
    @DisplayName("C4: the floor and ceiling are 3 and 200 code points")
    void honoursTheCodePointBounds() {
        assertThat(QueryShapeFrontDoor.fires(query("aB"))).isFalse();           // 2
        assertThat(QueryShapeFrontDoor.fires(query("aBc"))).isTrue();           // 3
        assertThat(QueryShapeFrontDoor.fires(query("aB" + "c".repeat(198)))).isTrue();   // 200
        assertThat(QueryShapeFrontDoor.fires(query("aB" + "c".repeat(199)))).isFalse();  // 201
    }

    @Test
    @DisplayName("C4: the bound is code points, not String.length")
    void countsCodePointsAndNotCharUnits() {
        // U+1D41A MATHEMATICAL BOLD SMALL A is a LETTER on the astral plane: it is inside the name
        // alphabet, and it costs two char units per code point. 150 of them plus "aB" is 152 code
        // points -- inside the 200 bound -- and 302 char units, outside it. A length-based bound
        // rejects this query; a code-point bound must accept it.
        String astralLetters = "\uD835\uDC1A".repeat(150);
        String q = "aB" + astralLetters + "c";
        assertThat(q.length()).isEqualTo(303);
        assertThat(q.codePointCount(0, q.length())).isEqualTo(153);
        assertThat(Character.isLetter(q.codePointAt(2))).isTrue();

        assertThat(QueryShapeFrontDoor.fires(query(q))).isTrue();
    }

    @Test
    @DisplayName("C3b: an astral-final query passes shape and composition and the grammar rejects it")
    void isRejectedByTheReusedGrammarWhenAWordBoundaryCannotClose() {
        // The same query WITHOUT the trailing ASCII letter. Java's \b is ASCII-\w, so a run that
        // ends on an astral letter has no closing word boundary and the reused recognisers match
        // nothing -- measured, not assumed. It is therefore a third FR-003 witness beside Test_ and
        // Ab_: this class's own predicates accept it and the grammar is what turns it down.
        String q = "aB" + "\uD835\uDC1A".repeat(150);

        assertThat(QueryShapeFrontDoor.shapeAndComposition(q)).isTrue();
        assertThat(QueryShapeFrontDoor.fires(query(q))).isFalse();
    }

    @Test
    @DisplayName("C5: an emoji is not a name character, however many code points it costs")
    void rejectsAnAstralCharacterThatIsNotALetter() {
        assertThat(QueryShapeFrontDoor.fires(query("aB\uD83D\uDE00"))).isFalse();
    }

    // --- C5: the alphabet --------------------------------------------------------------------

    @ParameterizedTest(name = "outside the name alphabet: {0}")
    @ValueSource(strings = {"Foo..Bar", ".FooBar", "FooBar.", "#FooBar", "FooBar#", "Foo-Bar",
            "Foo/Bar", "Foo Bar", "Foo(Bar"})
    void rejectsWhatIsNotAName(String q) {
        assertThat(QueryShapeFrontDoor.fires(query(q))).isFalse();
    }

    // --- C6: a scoped search is a deliberate lexical act --------------------------------------

    @Test
    @DisplayName("C6: any narrowing suppresses the hint")
    void staysSilentWhenTheCallerNarrowedTheSearch() {
        for (SourceSearchRequest narrowed : List.of(
                new SourceSearchRequest("PatientService", 50, 65536, 2, 200, "src/", null, null),
                new SourceSearchRequest("PatientService", 50, 65536, 2, 200, null, "**/*.java", null),
                new SourceSearchRequest("PatientService", 50, 65536, 2, 200, null, null, "java"))) {
            assertThat(QueryShapeFrontDoor.fires(narrowed))
                    .as("narrowed by %s/%s/%s", narrowed.pathPrefix(), narrowed.pathGlob(),
                            narrowed.extension())
                    .isFalse();
        }
        assertThat(QueryShapeFrontDoor.fires(query("PatientService"))).isTrue();
    }

    // --- C3/claim 6: the shipped rule is a STRICT NARROWING of the registered v1 rule -----------

    @Test
    @DisplayName("the composition predicate can only remove firings, never add one")
    void theShippedRuleIsAStrictNarrowingOfTheRegisteredV1Rule() throws Exception {
        // `firesV1` is the registration-1 decision as the measurement harness recorded it BEFORE
        // this class existed, so this is not the class checking itself. A change that loosened the
        // shape predicate in the same edit that added composition would show up here as a case the
        // shipped rule fires on and v1 does not.
        com.fasterxml.jackson.databind.JsonNode fixture = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(java.nio.file.Files.readString(QueryShapeDecisionFixtureTest.fixturePath()));

        List<String> widened = new java.util.ArrayList<>();
        int shipped = 0;
        int v1 = 0;
        for (com.fasterxml.jackson.databind.JsonNode each : fixture.get("cases")) {
            boolean firesV1 = each.get("firesV1").asBoolean();
            boolean firesShipped =
                    QueryShapeFrontDoor.fires(new SourceSearchRequest(each.get("query").asText()));
            shipped += firesShipped ? 1 : 0;
            v1 += firesV1 ? 1 : 0;
            if (firesShipped && !firesV1) {
                widened.add(each.get("query").asText());
            }
        }

        assertThat(v1).as("the registered v1 rule's firing count").isEqualTo(697);
        assertThat(shipped).as("the shipped rule's firing count").isEqualTo(633);
        assertThat(widened).as("queries the shipped rule fires on that v1 did not").isEmpty();
    }

    // --- C16: linear on caller-controlled input ------------------------------------------------

    @Test
    @DisplayName("C16: the 391 adversarial class classifies in under 50 ms")
    void isLinearOnTheInputThatUsedToBacktrack() {
        // Feature 391 measured this exact shape at 4,895 ms (16,000 humps) and 6,330 ms (32,002
        // characters) before its atomic group and flat pattern. The margin here is two orders of
        // magnitude, so the assertion is stable rather than a timing coin-flip.
        String adversarial = "a" + "Aa".repeat(16000) + "_";
        for (int warmup = 0; warmup < 3; warmup++) {
            QueryShapeFrontDoor.fires(query(adversarial));
        }
        long startedNanos = System.nanoTime();
        boolean fired = QueryShapeFrontDoor.fires(query(adversarial));
        long elapsedMillis = (System.nanoTime() - startedNanos) / 1_000_000L;

        assertThat(fired).isFalse();
        assertThat(elapsedMillis).isLessThan(50L);
    }

    @Test
    @DisplayName("C16/SC-004: the 32,768-character sibling of that input is cheap too")
    void isLinearOnTheLongerSiblingSpecifiedBySc004() {
        // SC-004 names two inputs and the shorter one alone would leave the claim half-tested.
        //
        // What this does NOT assert, stated because an earlier comment here claimed it did: the
        // EVALUATION ORDER is currently unobservable. Feature 391 already made the recognisers cheap
        // on exactly this input class -- extract() over these 32,768 characters costs ~1 ms and
        // returns nothing -- so moving the code-point ceiling after the grammar, or deleting it,
        // leaves this test green. The ceiling is defence in depth against a FUTURE recogniser that
        // is not linear, and no test in this feature can fail on its position. 391's own timing
        // tests are the live guard for the patterns themselves.
        String adversarial = ("a" + "Aa".repeat(16383) + "_");
        assertThat(adversarial).hasSize(32768);
        for (int warmup = 0; warmup < 3; warmup++) {
            QueryShapeFrontDoor.fires(query(adversarial));
        }
        long startedNanos = System.nanoTime();
        boolean fired = QueryShapeFrontDoor.fires(query(adversarial));
        long elapsedMillis = (System.nanoTime() - startedNanos) / 1_000_000L;

        assertThat(fired).isFalse();
        assertThat(elapsedMillis).isLessThan(50L);
    }
}
