package io.effective.retrieval.plugin.lexicaljoin;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Feature 287 (AC-001/AC-002/AC-016, FR-016/FR-017/FR-018) — the pure-static anti-fabrication gate.
 * Each accept/reject token is a distinct parameterized case with an exact expected boolean.
 */
class LexicalGateTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "C_RESOURCES_READBYID", // single-letter first segment — the FR-016 regression pin
            "db.vfs.driver"
    })
    void isDistinctiveJoinTokenAcceptsDistinctiveTokens(String token) {
        assertThat(LexicalGate.isDistinctiveJoinToken(token)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "true", "false", "yes", "no", "on", "off",
            "default", "auto", "null",
            "1024m", "30s", "42",
            "id", "SELECT",
            "C RESOURCES", // space-bearing
            "resource" // single lowercase dictionary word, no separator
    })
    void isDistinctiveJoinTokenRejectsEveryNegativeControl(String token) {
        assertThat(LexicalGate.isDistinctiveJoinToken(token)).isFalse();
    }

    @org.junit.jupiter.api.Test
    void isDistinctiveJoinTokenRejectsNull() {
        assertThat(LexicalGate.isDistinctiveJoinToken(null)).isFalse();
    }

    @org.junit.jupiter.api.Test
    void isFqnAcceptsAWellFormedFullyQualifiedClassName() {
        assertThat(LexicalGate.isFqn("org.opencms.db.mysql.CmsStorageVfsDriver")).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "com.example.Outer$Inner", // inner-class FQN, v1 Non-Goal (AC-016)
            "default", // stopword
            "not.a.fqn", // no capitalized simple name
            "SingleSegment", // fewer than 2 lowercase package segments
            "com.example.Has Space"
    })
    void isFqnRejects(String token) {
        assertThat(LexicalGate.isFqn(token)).isFalse();
    }

    @org.junit.jupiter.api.Test
    void isFqnRejectsNull() {
        assertThat(LexicalGate.isFqn(null)).isFalse();
    }

    @ParameterizedTest
    @CsvSource({
            "true, true", "TRUE, true", "False, true", "yes, true", "NO, true", "on, true", "OFF, true",
            "null, true", "none, true", "default, true", "AUTO, true",
            "42, true", "1024m, true", "30s, true",
            "resource, true",
            "C_RESOURCES_READBYID, false", "db.vfs.driver, false"
    })
    void isStopwordIsCaseInsensitiveAndCoversEveryRejectCategory(String token, boolean expected) {
        assertThat(LexicalGate.isStopword(token)).isEqualTo(expected);
    }

    @org.junit.jupiter.api.Test
    void isStopwordRejectsNullAsAStopword() {
        assertThat(LexicalGate.isStopword(null)).isTrue();
    }
}
