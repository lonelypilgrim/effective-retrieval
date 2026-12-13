package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Feature 472 FR-001 / FR-002 / FR-008: the composite-token and verbatim-occurrence predicate.
 * Every boundary is asserted on both sides (TQ-006).
 */
class VerbatimTokenSupportTest {

    private static boolean occurs(String text, String token) {
        return VerbatimTokenSupport.occursVerbatim(text, VerbatimTokenSupport.compile(token));
    }

    @Nested
    @DisplayName("FR-001 composite tokens")
    class Composite {

        @Test
        void aDottedTokenIsCompositeAndKeepsItsSpelling() {
            assertThat(VerbatimTokenSupport.compositeTokens("c.patient.patientId"))
                    .containsExactly("c.patient.patientId");
        }

        @ParameterizedTest
        @ValueSource(strings = {"a.b1", "a_b1", "a-b1", "a:b1", "a/b1", "a#b1", "a$b1"})
        void eachJoinerMakesATokenComposite(String token) {
            assertThat(VerbatimTokenSupport.compositeTokens(token)).containsExactly(token);
        }

        @ParameterizedTest
        @ValueSource(strings = {"patient", "Patient", "PATIENT", "HTTP", "id", "total", "x9y8z7"})
        void aPlainWordOrAllCapsAcronymIsNotComposite(String token) {
            assertThat(VerbatimTokenSupport.compositeTokens(token)).isEmpty();
        }

        @Test
        void aLowerToUpperTransitionIsComposite() {
            assertThat(VerbatimTokenSupport.compositeTokens("totalRows")).containsExactly("totalRows");
        }

        @Test
        void twoUppersFollowedByALowerIsComposite() {
            assertThat(VerbatimTokenSupport.compositeTokens("XMLParser")).containsExactly("XMLParser");
        }

        @Test
        void aTrailingUppercaseRunAfterALowerIsComposite() {
            // lower→upper at "eH": the camel rule, not the acronym rule.
            assertThat(VerbatimTokenSupport.compositeTokens("sendHTTP")).containsExactly("sendHTTP");
        }

        @Test
        void lengthTwoIsTooShortAndLengthThreeIsEnough() {
            assertThat(VerbatimTokenSupport.compositeTokens("aB")).isEmpty();
            assertThat(VerbatimTokenSupport.compositeTokens("a.b")).containsExactly("a.b");
        }

        @Test
        void twoHundredCodePointsIsKeptAndTwoHundredOneIsNot() {
            // A supplementary code point counts once, so the bound is on code points, not chars.
            String head = "𝐀.";                         // U+1D400 (a letter) + '.' = 2 code points
            String ok = head + "a".repeat(198);                    // 200 code points, 201 chars
            String over = head + "a".repeat(199);                  // 201 code points
            assertThat(ok.codePointCount(0, ok.length())).isEqualTo(200);
            assertThat(VerbatimTokenSupport.compositeTokens(ok)).containsExactly(ok);
            assertThat(VerbatimTokenSupport.compositeTokens(over)).isEmpty();
        }

        @Test
        void oneLetterOrDigitIsTooFewAndTwoIsEnough() {
            assertThat(VerbatimTokenSupport.compositeTokens("a.-")).isEmpty();
            assertThat(VerbatimTokenSupport.compositeTokens("a.1")).containsExactly("a.1");
        }

        @Test
        void tokensAreSplitOnWhitespaceAndKeptInQueryOrder() {
            assertThat(VerbatimTokenSupport.compositeTokens("find auth/login\tthen c.patient.patientId\nnow"))
                    .containsExactly("auth/login", "c.patient.patientId");
        }

        @Test
        void unicodeSpacesSeparateTokens() {
            // U+00A0 no-break space and U+3000 ideographic space are Unicode White_Space.
            assertThat(VerbatimTokenSupport.compositeTokens("auth/login\u00A0c.patient.patientId\u3000x.y1"))
                    .containsExactly("auth/login", "c.patient.patientId", "x.y1");
        }

        @Test
        void nullAndBlankQueriesHaveNoTokens() {
            assertThat(VerbatimTokenSupport.compositeTokens(null)).isEmpty();
            assertThat(VerbatimTokenSupport.compositeTokens("   ")).isEmpty();
        }

        @Test
        void duplicatesDifferingOnlyInCaseKeepTheFirstSpelling() {
            assertThat(VerbatimTokenSupport.compositeTokens("Content-Type content-type CONTENT-TYPE"))
                    .containsExactly("Content-Type");
        }

        @Test
        void theSixteenthTokenIsKeptAndTheSeventeenthIsNot() {
            StringBuilder query = new StringBuilder();
            for (int i = 1; i <= 17; i++) {
                query.append("t.k").append(i).append(' ');
            }
            List<String> tokens = VerbatimTokenSupport.compositeTokens(query.toString());
            assertThat(VerbatimTokenSupport.MAX_COMPOSITE_TOKENS).isEqualTo(16);
            assertThat(tokens).hasSize(16).startsWith("t.k1").endsWith("t.k16").doesNotContain("t.k17");
        }

        @Test
        void theCapCountsCompositeTokensNotWords() {
            StringBuilder query = new StringBuilder("plain words come first ");
            for (int i = 1; i <= 16; i++) {
                query.append("t.k").append(i).append(" word ");
            }
            assertThat(VerbatimTokenSupport.compositeTokens(query.toString())).hasSize(16).endsWith("t.k16");
        }
    }

    @Nested
    @DisplayName("FR-001 surrounding punctuation")
    class Trimming {

        @ParameterizedTest
        @ValueSource(strings = {"\"a.b1\"", "'a.b1'", "`a.b1`", "(a.b1)", "[a.b1]", "{a.b1}", "<a.b1>",
                ",a.b1,", ";a.b1;", "!a.b1!", "?a.b1?"})
        void bothEndsLoseQuotesBracketsAndSentencePunctuation(String raw) {
            assertThat(VerbatimTokenSupport.compositeTokens(raw)).containsExactly("a.b1");
        }

        @Test
        void trimmingRepeatsUntilNeitherEndChanges() {
            assertThat(VerbatimTokenSupport.compositeTokens("(\"acct1.Signature\")"))
                    .containsExactly("acct1.Signature");
            assertThat(VerbatimTokenSupport.compositeTokens("auth/login?")).containsExactly("auth/login");
        }

        @ParameterizedTest
        @ValueSource(strings = {"a.b1.", "a.b1:", "a.b1/", "a.b1./:"})
        void trailingDotColonAndSlashAreTrimmed(String raw) {
            assertThat(VerbatimTokenSupport.compositeTokens(raw)).containsExactly("a.b1");
        }

        @Test
        void aLeadingDotColonOrSlashIsKept() {
            assertThat(VerbatimTokenSupport.compositeTokens("._domainkey.")).containsExactly("._domainkey");
            assertThat(VerbatimTokenSupport.compositeTokens("/auth/login")).containsExactly("/auth/login");
            assertThat(VerbatimTokenSupport.compositeTokens(":ab1")).containsExactly(":ab1");
        }

        @Test
        void aRunThatIsOnlyPunctuationVanishes() {
            assertThat(VerbatimTokenSupport.compositeTokens("(\"\") -- a.b1")).containsExactly("a.b1");
        }

        @Test
        void trimmingHappensBeforeTheLengthTest() {
            // "(a.)" is 4 code points raw; trimming leaves "a" (1 code point): too short.
            assertThat(VerbatimTokenSupport.compositeTokens("(a.)")).isEmpty();
        }
    }

    @Nested
    @DisplayName("FR-002 verbatim occurrence")
    class Verbatim {

        @Test
        void aWholeMatchInsideAStringLiteralOccurs() {
            assertThat(occurs("query \"select c.patient.patientId from x\"", "c.patient.patientId")).isTrue();
        }

        @Test
        void matchingIsCaseInsensitive() {
            assertThat(occurs("header CONTENT-DISPOSITION here", "Content-Disposition")).isTrue();
            assertThat(occurs("header content-disposition here", "Content-Disposition")).isTrue();
        }

        @Test
        void matchingIsUnicodeCaseInsensitive() {
            assertThat(occurs("ÉTAT.Valeur", "état.valeur")).isTrue();
        }

        @Test
        void anAbsentTokenDoesNotOccur() {
            assertThat(occurs("c.patient and patientId apart", "c.patient.patientId")).isFalse();
        }

        @Test
        void theStartAndEndOfTheTextAreBoundaries() {
            assertThat(occurs("auth/login", "auth/login")).isTrue();
            assertThat(occurs("auth/login tail", "auth/login")).isTrue();
            assertThat(occurs("head auth/login", "auth/login")).isTrue();
        }

        @ParameterizedTest
        @ValueSource(strings = {"x", "7", "_", "$", "é"})
        void aNameCharacterBeforeBlocks(String before) {
            assertThat(occurs("a " + before + "totalRows b", "totalRows")).isFalse();
        }

        @ParameterizedTest
        @ValueSource(strings = {"x", "7", "_", "$", "é"})
        void aNameCharacterAfterBlocks(String after) {
            assertThat(occurs("a totalRows" + after + " b", "totalRows")).isFalse();
        }

        @ParameterizedTest
        @ValueSource(strings = {" ", "\"", "(", "=", "+", ","})
        void aNonNameNonJoinerNeighbourDoesNotBlock(String neighbour) {
            assertThat(occurs("a" + neighbour + "totalRows" + neighbour + "b", "totalRows")).isTrue();
        }

        @ParameterizedTest
        @ValueSource(strings = {".", "/", "-", ":", "#"})
        void aJoinerThenANameCharacterAfterBlocks(String joiner) {
            assertThat(occurs("org.openmrs" + joiner + "api", "org.openmrs")).isFalse();
        }

        @ParameterizedTest
        @ValueSource(strings = {".", "/", "-", ":", "#"})
        void aNameCharacterThenAJoinerBeforeBlocks(String joiner) {
            assertThat(occurs("com" + joiner + "org.openmrs end", "org.openmrs")).isFalse();
        }

        @ParameterizedTest
        @ValueSource(strings = {".", "/", "-", ":", "#"})
        void aLoneJoinerAfterDoesNotBlock(String joiner) {
            assertThat(occurs("x org.openmrs" + joiner + " y", "org.openmrs")).isTrue();
            assertThat(occurs("x org.openmrs" + joiner, "org.openmrs")).isTrue();
        }

        @ParameterizedTest
        @ValueSource(strings = {".", "/", "-", ":", "#"})
        void aLoneJoinerBeforeDoesNotBlock(String joiner) {
            assertThat(occurs("x " + joiner + "org.openmrs y", "org.openmrs")).isTrue();
            assertThat(occurs(joiner + "org.openmrs", "org.openmrs")).isTrue();
        }

        @Test
        void twoJoinersBeforeATokenDoNotContinueAName() {
            // The joined-continuation rule looks one code point beyond the joiner: another joiner is not a
            // name character, so "../totalRows" and "x..totalRows" stand alone while "x.totalRows" does not.
            assertThat(occurs("../totalRows", "totalRows")).isTrue();
            assertThat(occurs("x..totalRows", "totalRows")).isTrue();
            assertThat(occurs("x/.totalRows", "totalRows")).isTrue();
            assertThat(occurs("x.totalRows", "totalRows")).isFalse();
            assertThat(occurs("totalRows..x", "totalRows")).isTrue();
        }

        @Test
        void thePackagePathCaseFromFeature133IsRejected() {
            assertThat(occurs("org.openmrs.api.PatientService", "org.openmrs")).isFalse();
            assertThat(occurs("org.openmrs.api.PatientService", "api.PatientService")).isFalse();
        }

        @Test
        void theOfbizDomainKeyLiteralOccursButAJoinedSelectorDoesNot() {
            assertThat(occurs("String s = \"._domainkey.\";", "_domainkey")).isTrue();
            assertThat(occurs("selector._domainkey.example", "_domainkey")).isFalse();
        }

        @Test
        void aSlashLedRouteOccursInsideItsLiteral() {
            assertThat(occurs("@Route(\"/auth/login\")", "auth/login")).isTrue();
        }

        @Test
        void aBlockedFirstMatchDoesNotHideALaterValidOne() {
            assertThat(occurs("org.openmrs.api.X then org.openmrs alone", "org.openmrs")).isTrue();
            assertThat(occurs("xtotalRows then totalRows", "totalRows")).isTrue();
        }

        @Test
        void overlappingCandidatesAreAllTried() {
            // The first "a.b1" (offset 2) follows "a." and is blocked; scanning resumes one code point
            // later, not after the blocked match's end, and finds the standalone copy.
            assertThat(occurs("a.a.b1 a.b1", "a.b1")).isTrue();
            assertThat(occurs("a.a.b1", "a.b1")).isFalse();
        }

        @Test
        void aSupplementaryLetterNeighbourBlocks() {
            assertThat(occurs("𝐀totalRows", "totalRows")).isFalse();
            assertThat(occurs("totalRows𝐀", "totalRows")).isFalse();
        }

        @Test
        void aSupplementaryLetterBeyondAJoinerBlocksOnEitherSide() {
            // The joined-continuation rule must step over the joiner by code point, not by char.
            assertThat(occurs("\uD835\uDC00.totalRows", "totalRows")).isFalse();
            assertThat(occurs("totalRows.\uD835\uDC00", "totalRows")).isFalse();
        }

        @Test
        void aSupplementaryNonLetterNeighbourDoesNotBlock() {
            // U+1F600 is not a letter or digit: a boundary, alone or beyond a joiner.
            assertThat(occurs("\uD83D\uDE00totalRows\uD83D\uDE00", "totalRows")).isTrue();
            assertThat(occurs("\uD83D\uDE00.totalRows.\uD83D\uDE00", "totalRows")).isTrue();
        }

        @Test
        void nullAndEmptyTextNeverContainAToken() {
            Pattern token = VerbatimTokenSupport.compile("totalRows");
            assertThat(VerbatimTokenSupport.occursVerbatim(null, token)).isFalse();
            assertThat(VerbatimTokenSupport.occursVerbatim("", token)).isFalse();
        }

        @Test
        void regexMetacharactersInATokenAreLiteral() {
            assertThat(occurs("a$b1 here", "a$b1")).isTrue();
            assertThat(occurs("a.b1", "a$b1")).isFalse();
            assertThat(occurs("aXb1", "a.b1")).isFalse();
        }

        @Test
        void anyOccursIsTrueWhenOneOfSeveralTokensOccurs() {
            List<Pattern> tokens = List.of(VerbatimTokenSupport.compile("no.such1"),
                    VerbatimTokenSupport.compile("auth/login"));
            assertThat(VerbatimTokenSupport.anyOccursVerbatim("x \"/auth/login\" y", tokens)).isTrue();
            assertThat(VerbatimTokenSupport.anyOccursVerbatim("x \"/auth/logout\" y", tokens)).isFalse();
            assertThat(VerbatimTokenSupport.anyOccursVerbatim("x", List.of())).isFalse();
        }
    }
}
