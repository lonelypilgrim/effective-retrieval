package io.effective.retrieval.core.api.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Feature 480 (FR-001, FR-006, FR-007): the boundaries of the shared lead-line and literal rules, one row per
 * boundary. Each row is a case the rule must decide one way and a plausible implementation would decide the
 * other; the comment on a group names the mistake it catches.
 */
class QueryLiteralsBoundaryTest {

    private static List<String> split(String pipeSeparated) {
        return pipeSeparated == null || pipeSeparated.isEmpty() ? List.of() : Arrays.asList(pipeSeparated.split("\\|"));
    }

    // ---- isLiteral: a joiner must sit BETWEEN two letters or digits, and a letter must be present

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource(delimiter = ';', value = {
            "read-only;true",
            "a-b;true",
            "x.y;true",
            "HTTP/2;true",
            "host:port;true",
            "v1.2;true",            // a letter anywhere is enough
            "1-2;false",            // no letter: a range or a date fragment
            "10.0.0;false",
            "-ab;false",            // leading joiner joins nothing
            "ab-;false",            // trailing joiner joins nothing
            "a--b;false",           // neither dash sits between two letters or digits
            "a_b;false",            // underscore is a name character, not a joiner
            "a#b;false",            // # continues a match but does not make a literal
            "ab;false",
            "a-;false",             // under MIN_CODE_POINTS
            "été-à;true",   // letters are Unicode letters
            "中-文;true"})
    void aLiteralJoinsLettersOrDigitsAndHoldsALetter(String token, boolean literal) {
        assertThat(QueryLiterals.isLiteral(token)).isEqualTo(literal);
    }

    @Test
    void lengthIsCountedInCodePointsNotUtf16Units() {
        String astral = "𝐀";   // MATHEMATICAL BOLD CAPITAL A: one code point, two chars
        assertThat(QueryLiterals.isLiteral(astral + "-" + astral)).isTrue();   // 3 code points
        String atMax = "a-" + "b".repeat(QueryLiterals.MAX_CODE_POINTS - 2);
        assertThat(QueryLiterals.isLiteral(atMax)).isTrue();
        assertThat(QueryLiterals.isLiteral(atMax + "b")).isFalse();
        String astralAtMax = "a-" + astral.repeat(QueryLiterals.MAX_CODE_POINTS - 2);
        assertThat(QueryLiterals.isLiteral(astralAtMax)).isTrue();
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"org.x.Foo.bar(Foo.java:12", "foo(a-b)", "call(x.y", "a-b)c"})
    void aTokenWithAParenthesisIsNeverALiteral(String token) {
        assertThat(QueryLiterals.isLiteral(token)).isFalse();
    }

    // ---- trim: quotes and brackets on both ends, `. : /` only trailing

    @ParameterizedTest(name = "[{0}] -> [{1}]")
    @CsvSource(delimiter = ';', value = {
            "\"token-validity-seconds\".;token-validity-seconds",
            "'read-only',;read-only",
            "`a-b`;a-b",
            "(see a-b);see a-b",
            "[x.y]:;x.y",
            "{a:b};a:b",
            "<k-v>;k-v",
            "a-b?!;a-b",
            "http://host/;http://host",
            ".hidden-file;.hidden-file",   // a leading dot is not trimmed: it may be part of the name
            "/usr/a-b;/usr/a-b",
            "\"\";''"})
    void trimRemovesWrappersButKeepsLeadingDotsAndSlashes(String run, String trimmed) {
        assertThat(QueryLiterals.trim(run)).isEqualTo(trimmed.equals("''") ? "" : trimmed);
    }

    // ---- standsAlone: glued name characters and joiner continuations both disqualify

    @ParameterizedTest(name = "[{0}] contains [{1}] alone: {2}")
    @CsvSource(delimiter = ';', value = {
            "key read-only = true;read-only;true",
            "\"read-only\";read-only;true",
            "xread-only;read-only;false",          // glued on the left
            "read-onlyx;read-only;false",          // glued on the right
            "a.read-only;read-only;false",         // continued through a joiner on the left
            "read-only.b;read-only;false",         // continued through a joiner on the right
            "read-only#b;read-only;false",         // # continues too
            "read-only.;read-only;true",           // a trailing joiner with nothing after it ends the run
            ".read-only;read-only;true",           // a leading joiner with nothing before it
            "_read-only;read-only;false",          // underscore is a name character
            "$read-only;read-only;false",
            "read-only read-onlyx;read-only;true", // the first occurrence stands alone
            "xread-only read-only;read-only;true", // the second one does
            "READ-ONLY;read-only;true",            // case-insensitive
            "réad-only;read-only;false"})
    void occursVerbatimRequiresAStandAloneRun(String text, String form, boolean expected) {
        assertThat(QueryLiterals.occursVerbatim(text, form)).isEqualTo(expected);
    }

    @Test
    void occursVerbatimRejectsNullEmptyAndTooShortInputs() {
        assertThat(QueryLiterals.occursVerbatim(null, "a-b")).isFalse();
        assertThat(QueryLiterals.occursVerbatim("a-b", null)).isFalse();
        assertThat(QueryLiterals.occursVerbatim("a-b", "")).isFalse();
        assertThat(QueryLiterals.occursVerbatim("a-", "a-b")).isFalse();
    }

    @Test
    void aRegexMetacharacterInTheFormIsMatchedLiterally() {
        assertThat(QueryLiterals.occursVerbatim("value a.b here", "a.b")).isTrue();
        assertThat(QueryLiterals.occursVerbatim("value axb here", "a.b")).isFalse();
        assertThat(QueryLiterals.occursVerbatim("value a+b:c here", "a+b:c")).isTrue();
    }

    // ---- forms: backoff over dotted NAME segments only, at most MAX_BACKOFF, never below two parts

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource(delimiter = ';', value = {
            "spring.jpa.hibernate.ddl-auto;spring.jpa.hibernate.ddl-auto|spring.jpa.hibernate|spring.jpa",
            "server.port;server.port",
            "v1.2.3-beta;v1.2.3-beta",                     // a digit segment is never dropped
            "release-1.2.x;release-1.2.x|release-1.2",     // `x` is a name segment; `2` is not
            "a.b.c.d.e;a.b.c.d.e|a.b.c.d|a.b.c|a.b",       // the fourth form is the MAX_BACKOFF-th
            "org.acme.Foo;''",                             // a Java name: no forms at all
            "org.acme.Foo-bar.baz;org.acme.Foo-bar.baz|org.acme.Foo-bar|org.acme",  // `Foo-bar` is not an identifier
            "com.acme.my-app.Main;com.acme.my-app|com.acme",
            "Content-Type;Content-Type",
            "HTTP/1.1;HTTP/1.1",
            "a:b.c;a:b.c|a:b"})
    void backoffFollowsTheDottedNameRule(String candidate, String expected) {
        List<String> want = expected.equals("''") ? List.of() : split(expected);
        assertThat(QueryLiterals.forms(candidate)).containsExactlyElementsOf(want);
    }

    @Test
    void everyFormIsItselfALiteralAndAPrefixOfTheCandidate() {
        for (String candidate : List.of("a.b.c.d.e.f.g", "org.wildfly.security.security-domain.ManagementDomain",
                "spring.jpa.hibernate.ddl-auto", "x-y.z.w")) {
            for (String form : QueryLiterals.forms(candidate)) {
                assertThat(QueryLiterals.isLiteral(form)).as(form).isTrue();
                assertThat(candidate).startsWith(form);
            }
            assertThat(QueryLiterals.forms(candidate)).hasSizeLessThanOrEqualTo(1 + QueryLiterals.MAX_BACKOFF);
        }
    }

    // ---- leadLine: the blank second line is the whole signal

    @ParameterizedTest(name = "{index}")
    @CsvSource(delimiter = ';', value = {
            "Title\\n\\nbody;Title",
            "  Title  \\n\\nbody;Title",                     // stripped
            "Title\\n \\t \\nbody;Title",                    // a whitespace-only line is blank
            "Title\\r\\rbody;Title",                         // old Mac line ends
            "Title\\n\\n\\n\\nbody;Title",                   // several blank lines
            "Title\\nbody\\n\\nmore;NULL",                   // second line not blank
            "...\\n\\nbody;NULL",                            // nothing searchable in the title
            "Title\\n\\n...;NULL",                           // nothing searchable after it
            "Title\\n\\n;NULL"})
    void theLeadLineNeedsASearchableTitleABlankLineAndASearchableBody(String escaped, String expected) {
        String query = escaped.replace("\\n", "\n").replace("\\r", "\r").replace("\\t", "\t");
        assertThat(QueryLiterals.leadLine(query)).isEqualTo(expected.equals("NULL") ? null : expected);
    }

    // ---- candidates on realistic report text

    @Test
    void aSpringSecurityReportYieldsItsAttributeNames() {
        String report = "Can not parameterize remember me \"token-validity-seconds\"\n\nA property expression is"
                + " not resolved for attribute \"token-validity-seconds\". <s:remember-me key=\"x\" "
                + "use-secure-cookie=\"true\"/>";
        assertThat(QueryLiterals.candidates(report, QueryLiterals.MAX_LITERALS))
                .startsWith("token-validity-seconds", "s:remember-me");
    }

    @Test
    void aWildflyReportYieldsItsCapabilityAndCliStrings() {
        String report = "embed-server does not start with standalone-elytron.xml\n\n1) ./jboss-cli.sh\n2) "
                + "embed-server --std-out=echo -c=standalone-elytron.xml\n3) server is missing "
                + "org.wildfly.security.security-domain.ManagementDomain, which is registered";
        List<String> got = QueryLiterals.candidates(report, QueryLiterals.MAX_LITERALS);
        assertThat(got).contains("embed-server", "standalone-elytron.xml",
                "org.wildfly.security.security-domain.ManagementDomain");
        assertThat(got).doesNotHaveDuplicates().hasSizeLessThanOrEqualTo(QueryLiterals.MAX_LITERALS);
    }

    @Test
    void candidatesKeepQueryOrderAndTheFirstSpellingOfADuplicate() {
        assertThat(QueryLiterals.candidates("Read-Only then read-only then a-b then READ-ONLY", 8))
                .containsExactly("Read-Only", "a-b");
    }

    @Test
    void blankOrNullTextHasNoCandidates() {
        assertThat(QueryLiterals.candidates(null, 8)).isEmpty();
        assertThat(QueryLiterals.candidates("   \n\t ", 8)).isEmpty();
        assertThat(QueryLiterals.candidates("a-b", -1)).isEmpty();
    }

    @Test
    void theSignalStrengthsAreThoseTheGridChose() {
        assertThat(QueryLiterals.LEAD_BOOST).isEqualTo(2.0);
        assertThat(QueryLiterals.LITERAL_FRACTION).isEqualTo(0.5);
        assertThat(QueryLiterals.RARE_LITERAL_MAX_DOCS).isEqualTo(5);
    }
}
