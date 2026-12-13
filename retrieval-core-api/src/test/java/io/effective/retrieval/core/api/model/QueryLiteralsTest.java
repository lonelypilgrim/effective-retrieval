package io.effective.retrieval.core.api.model;

import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Feature 480 (FR-001, FR-006, FR-007): the shared lead-line and literal-candidate rules. */
class QueryLiteralsTest {

    @Test
    void anIssueShapedQueryHasItsTitleAsLeadLine() {
        assertThat(QueryLiterals.leadLine("Camel properties component\n\nThe component should ref blueprint"))
                .isEqualTo("Camel properties component");
    }

    @Test
    void crlfAndOtherLineTerminatorsAreRecognised() {
        assertThat(QueryLiterals.leadLine("Title here\r\n\r\nbody text")).isEqualTo("Title here");
        assertThat(QueryLiterals.leadLine("Title here  body text")).isEqualTo("Title here");
    }

    @Test
    void aStackTraceOrLogHasNoLeadLine() {
        // No blank line under the first line: a trace's generic first line must not be weighted.
        assertThat(QueryLiterals.leadLine("java.lang.NullPointerException: null\n\tat com.acme.UserService.save(UserService.java:42)"))
                .isNull();
    }

    @Test
    void aSingleLineOrATitleWithNoBodyHasNoLeadLine() {
        assertThat(QueryLiterals.leadLine("PatientService callers")).isNull();
        assertThat(QueryLiterals.leadLine("Title only\n\n   \n")).isNull();
        assertThat(QueryLiterals.leadLine("\n\nbody after a blank first line")).isNull();
        assertThat(QueryLiterals.leadLine("")).isNull();
        assertThat(QueryLiterals.leadLine(null)).isNull();
    }

    @Test
    void quotedConfigurationKeysCapabilityNamesAndProtocolStringsAreCandidates() {
        List<String> got = QueryLiterals.candidates(
                "Can not parameterize remember me \"token-validity-seconds\". Capability "
                        + "org.wildfly.security.security-domain.ManagementDomain over HTTP/1.1, see a:b",
                QueryLiterals.MAX_LITERALS);

        assertThat(got).containsExactly("token-validity-seconds",
                "org.wildfly.security.security-domain.ManagementDomain", "HTTP/1.1", "a:b");
    }

    @Test
    void camelCaseIdentifiersPlainWordsAndNumbersAreNotCandidates() {
        assertThat(QueryLiterals.candidates("PasswordEncoderParser fails at 10.0.0 and 1-2 in version", 8)).isEmpty();
    }

    @Test
    void candidatesAreDeduplicatedCaseInsensitivelyAndCapped() {
        assertThat(QueryLiterals.candidates("read-only Read-Only a-b c-d e-f g-h i-j k-l m-n o-p q-r", 8))
                .hasSize(8).first().isEqualTo("read-only");
        assertThat(QueryLiterals.candidates("x-y", 0)).isEmpty();
    }

    @Test
    void lengthBoundsFollow472() {
        assertThat(QueryLiterals.candidates("a-", 8)).isEmpty();
        assertThat(QueryLiterals.candidates("a-" + "b".repeat(QueryLiterals.MAX_CODE_POINTS), 8)).isEmpty();
        assertThat(QueryLiterals.candidates("a-b", 8)).containsExactly("a-b");
    }

    @Test
    void dottedBackoffDropsTrailingSegmentsAndSkipsJavaNames() {
        // The whole token ends in a Java type name, so it is skipped; its prefixes are tried, longest first.
        assertThat(QueryLiterals.forms("org.wildfly.security.security-domain.ManagementDomain"))
                .containsExactly("org.wildfly.security.security-domain", "org.wildfly.security", "org.wildfly");
    }

    @Test
    void backoffIsBoundedAndStopsAtTwoParts() {
        assertThat(QueryLiterals.forms("a.b.c.d.e.f")).containsExactly("a.b.c.d.e.f", "a.b.c.d.e", "a.b.c.d", "a.b.c");
        assertThat(QueryLiterals.forms("spring.datasource")).containsExactly("spring.datasource");
        assertThat(QueryLiterals.forms("token-validity-seconds")).containsExactly("token-validity-seconds");
    }

    @Test
    void anAllUpperCaseSegmentIsNotAJavaName() {
        assertThat(QueryLiterals.forms("HTTP/1.1")).containsExactly("HTTP/1.1");
    }

    @Test
    void undottedTitleCaseLiteralsAreNotJavaNames() {
        assertThat(QueryLiterals.forms("Content-Type")).containsExactly("Content-Type");
        assertThat(QueryLiterals.forms("X-Forwarded-For")).containsExactly("X-Forwarded-For");
        assertThat(QueryLiterals.candidates("the Content-Type header and X-Forwarded-For", 8))
                .containsExactly("Content-Type", "X-Forwarded-For");
    }

    @Test
    void aQualifiedJavaNameHasNoFormsSoItIsNotACandidate() {
        assertThat(QueryLiterals.forms("com.acme.UserService.save")).isEmpty();
        assertThat(QueryLiterals.forms("java.lang.IllegalStateException")).isEmpty();
        assertThat(QueryLiterals.candidates("com.acme.UserService.save fails", 8)).isEmpty();
        // An all-lower-case dotted key is not a Java name.
        assertThat(QueryLiterals.forms("spring.jpa.hibernate.ddl-auto")).first().isEqualTo("spring.jpa.hibernate.ddl-auto");
    }

    @Test
    void aStackTraceUsesNoCandidateSlotsSoALaterLiteralStillCounts() {
        StringBuilder trace = new StringBuilder("java.lang.IllegalStateException: boom\n");
        for (int i = 0; i < 20; i++) {
            trace.append("\tat org.acme.p").append(i).append(".Foo.bar(Foo.java:").append(i + 10).append(")\n");
        }
        trace.append("Caused by: org.hibernate.HibernateException: missing token-validity-seconds\n");

        assertThat(QueryLiterals.candidates(trace.toString(), QueryLiterals.MAX_LITERALS))
                .containsExactly("token-validity-seconds");
    }

    @Test
    void aVerbatimMatchMustStandAloneThroughJoiners() {
        assertThat(QueryLiterals.occursVerbatim("my-token-validity-seconds", "token-validity-seconds")).isFalse();
        assertThat(QueryLiterals.occursVerbatim("org.wildfly.security.sub", "org.wildfly.security")).isFalse();
        assertThat(QueryLiterals.occursVerbatim("key token-validity-seconds = 30", "token-validity-seconds")).isTrue();
        assertThat(QueryLiterals.occursVerbatim("\"TOKEN-VALIDITY-SECONDS\"", "token-validity-seconds")).isTrue();
        assertThat(QueryLiterals.occursVerbatim("token-validity-secondsX", "token-validity-seconds")).isFalse();
    }

    @Test
    void aLowerCaseFrameIsRejectedByTheParenthesisRuleAlone() {
        // No upper-case segment, so the Java-name skip cannot reject it: only the `(` rule does (diag gate r1).
        assertThat(QueryLiterals.candidates("at org.x.y.z.bar(baz.java:1)", 8)).isEmpty();
        assertThat(QueryLiterals.candidates("at org.x.y.z.bar", 8)).containsExactly("org.x.y.z.bar");
    }
}
