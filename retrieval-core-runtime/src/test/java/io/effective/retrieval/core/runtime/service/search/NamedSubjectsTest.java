package io.effective.retrieval.core.runtime.service.search;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.runtime.service.search.SubjectSeedResolver.ResolvedSubject;
import io.effective.retrieval.core.runtime.service.search.SubjectSeedResolver.Resolution;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Feature 483 (FR-001, FR-002, TQ-001): which resolved subjects the anchor may use. A subject is a
 * <em>named type subject</em> when its kind is a type kind and its stored simple name occurs in the
 * executed query as a whole identifier, with exact case.
 */
class NamedSubjectsTest {

    // ------------------------------------------------------------------ FR-002: the whole-identifier scan

    @Test
    void anExactOccurrenceSeparatedByWhiteSpaceNamesTheType() {
        assertThat(NamedSubjects.namedIn("Token", "comment line in Token parsing")).isTrue();
    }

    @Test
    void theMatchIsCaseSensitive() {
        assertThat(NamedSubjects.namedIn("Token", "comment line in token parsing")).isFalse();
        assertThat(NamedSubjects.namedIn("Token", "TOKEN parsing")).isFalse();
        assertThat(NamedSubjects.namedIn("CSVParser", "CsvParser fails")).isFalse();
    }

    @Test
    void aLongerIdentifierContainingTheNameDoesNotNameIt() {
        assertThat(NamedSubjects.namedIn("Token", "TokenType is wrong")).isFalse();
        assertThat(NamedSubjects.namedIn("Type", "TokenType is wrong")).isFalse();
        assertThat(NamedSubjects.namedIn("CSVParser", "CSVParserTest fails")).isFalse();
        assertThat(NamedSubjects.namedIn("Token", "Token_ is wrong")).isFalse();
        assertThat(NamedSubjects.namedIn("Token", "_Token is wrong")).isFalse();
        assertThat(NamedSubjects.namedIn("Token", "Token2 is wrong")).isFalse();
        assertThat(NamedSubjects.namedIn("Token", "MyToken is wrong")).isFalse();
    }

    @Test
    void aLaterWholeOccurrenceAfterAnEmbeddedOneStillNames() {
        assertThat(NamedSubjects.namedIn("Token", "TokenType and then Token")).isTrue();
        assertThat(NamedSubjects.namedIn("Token", "TokenToken Token")).isTrue();
        assertThat(NamedSubjects.namedIn("aa", "aaa aa")).isTrue();
        assertThat(NamedSubjects.namedIn("aa", "aaa aaa")).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "org.apache.commons.csv.CSVParser", "CSVParser#parse", "CSVParser.java:120", "(CSVParser)",
            "CSVParser,", "a:CSVParser", "x(CSVParser", "CSVParser)", "\tCSVParser\n", "CSVParser",
            "CSVParser at start", "ends with CSVParser", "[CSVParser]", "<CSVParser>", "\"CSVParser\"",
            "CSVParser$Inner", "Outer$CSVParser", "CSVParser-related", "CSVParser/other"})
    void everyNonIdentifierCodePointAndBothEndsAreBoundaries(String query) {
        assertThat(NamedSubjects.namedIn("CSVParser", query)).as(query).isTrue();
    }

    @Test
    void aBinaryNestedNameNamesBothParts() {
        assertThat(NamedSubjects.namedIn("Token", "Token$Type")).isTrue();
        assertThat(NamedSubjects.namedIn("Type", "Token$Type")).isTrue();
    }

    @Test
    void aNestedTypeIsNamedByItsSimpleName() {
        // java-source stores the declaration's own name for a nested type (`Type` for `Token.Type`).
        assertThat(NamedSubjects.namedIn("Type", "the Token.Type enum")).isTrue();
        assertThat(NamedSubjects.namedIn("Token.Type", "the Token.Type enum"))
                .as("a qualified stored name would still match whole, but java-source never stores one").isTrue();
    }

    @Test
    void unicodeLettersAndDigitsNextToTheNameAreIdentifierCharacters() {
        assertThat(NamedSubjects.namedIn("Token", "éToken")).isFalse();
        assertThat(NamedSubjects.namedIn("Token", "Tokené")).isFalse();
        assertThat(NamedSubjects.namedIn("Token", "Token٣")).as("Arabic-Indic digit three").isFalse();
        assertThat(NamedSubjects.namedIn("Token", "٣Token")).isFalse();
        // A supplementary letter: the code point before is read as one code point, not a lone surrogate.
        assertThat(NamedSubjects.namedIn("Token", "𝐀Token")).as("MATHEMATICAL BOLD CAPITAL A")
                .isFalse();
        assertThat(NamedSubjects.namedIn("Token", "Token𝐀")).isFalse();
        // A non-letter, non-digit symbol is a boundary, in or outside the BMP.
        assertThat(NamedSubjects.namedIn("Token", "→Token")).as("RIGHTWARDS ARROW").isTrue();
        assertThat(NamedSubjects.namedIn("Token", "Token😀")).as("an emoji").isTrue();
    }

    @Test
    void aBlankOrMissingNameIsNeverNamedAndAMissingQueryNamesNothing() {
        assertThat(NamedSubjects.namedIn("", "anything at all")).isFalse();
        assertThat(NamedSubjects.namedIn("   ", "a   b")).isFalse();
        assertThat(NamedSubjects.namedIn(null, "Token")).isFalse();
        assertThat(NamedSubjects.namedIn("Token", null)).isFalse();
        assertThat(NamedSubjects.namedIn("Token", "")).isFalse();
    }

    // ------------------------------------------------------------------ FR-001: type subjects

    @ParameterizedTest
    @ValueSource(strings = {"java.class", "java.interface", "java.enum", "java.record", "java.annotation"})
    void everyTypeKindIsATypeSubject(String kind) {
        assertThat(NamedSubjects.isTypeSubject(subject("Token", kind))).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"java.method", "java.field", "java.enum_constant", "java.constructor", "spring.bean",
            "jaxrs.endpoint", "db.table", "JAVA.CLASS", ""})
    void everyOtherKindIsNot(String kind) {
        assertThat(NamedSubjects.isTypeSubject(subject("Token", kind))).isFalse();
    }

    @Test
    void theTypeKindsAreTheMemberSeedExpandersSetNotACopy() {
        assertThat(SubjectMemberSeedExpander.TYPE_KINDS).containsExactlyInAnyOrder(
                "java.class", "java.interface", "java.enum", "java.record", "java.annotation");
        for (String kind : SubjectMemberSeedExpander.TYPE_KINDS) {
            assertThat(NamedSubjects.isTypeSubject(subject("Token", kind))).as(kind).isTrue();
        }
    }

    @Test
    void aNamedTypeSubjectNeedsBothItsKindAndItsName() {
        String query = "comment line in Token#COMMENT";

        assertThat(NamedSubjects.isNamedTypeSubject(subject("Token", "java.class"), query)).isTrue();
        assertThat(NamedSubjects.isNamedTypeSubject(subject("COMMENT", "java.enum_constant"), query))
                .as("a member is never anchored, even when its name and its type's name both appear").isFalse();
        assertThat(NamedSubjects.isNamedTypeSubject(subject("Tokenizer", "java.class"), query)).isFalse();
    }

    @Test
    void theCountOfSubjectsThatAreNotNamedTypeSubjects() {
        List<ResolvedSubject> subjects = List.of(subject("Token", "java.class"),
                subject("COMMENT", "java.enum_constant"), subject("Lexer", "java.class"),
                subject("Token", "java.interface"));

        assertThat(NamedSubjects.named(subjects, "Token#COMMENT is wrong"))
                .extracting(ResolvedSubject::artifactId)
                .containsExactly("java.class:Token", "java.interface:Token");
    }

    private static ResolvedSubject subject(String name, String kind) {
        return new ResolvedSubject(kind + ":" + name, kind, name, Confidence.EXACT, Resolution.UNIQUE);
    }
}
