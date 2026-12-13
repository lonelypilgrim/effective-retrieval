package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.plugin.lexicaljoin.LexicalGate;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Feature 287 (AC-017/FR-014) — cross-module gate parity. The distinctive-join-token shape/stopword
 * rules are DUPLICATED across two modules that cannot share a class (Principle I: java-source cannot
 * depend on the lexical-join plugin): {@code LexicalGate.isDistinctiveJoinToken}
 * ({@code retrieval-plugin-lexical-join}) and the package-visible
 * {@code JavaDistinctiveLiteralPredicate.isDistinctiveJoinToken} ({@code retrieval-plugin-java-source}).
 *
 * <p>This test lives in {@code retrieval-tests} (the cross-module module, which may take test-scoped
 * dependencies on BOTH plugins so NEITHER production plugin depends on the other) and is declared in
 * package {@code io.effective.retrieval.plugin.java} so it can see the package-visible predicate. It
 * drives the FULL AC-001+AC-002 accept/reject token matrix through both and asserts identical verdicts,
 * so the two copies cannot silently drift.
 */
class LexicalGateParityTest {

    // The full AC-001 (accept) + AC-002 (reject) token matrix. "SP" stands in for a literal space so
    // @CsvSource can carry the space-bearing negative control.
    @ParameterizedTest
    @CsvSource({
            // ACCEPT (AC-001)
            "C_RESOURCES_READBYID, true",
            "db.vfs.driver, true",
            // REJECT (AC-002)
            "true, false",
            "false, false",
            "yes, false",
            "no, false",
            "on, false",
            "off, false",
            "default, false",
            "auto, false",
            "null, false",
            "1024m, false",
            "30s, false",
            "42, false",
            "id, false",
            "SELECT, false",
            "resource, false",
    })
    void gateAndJavaSourcePredicateAgreeOnEveryToken(String token, boolean expected) {
        assertThat(LexicalGate.isDistinctiveJoinToken(token)).isEqualTo(expected);
        assertThat(JavaDistinctiveLiteralPredicate.isDistinctiveJoinToken(token)).isEqualTo(expected);
    }

    // The space-bearing negative control ("C RESOURCES") can't ride a CSV column comfortably; asserted
    // directly so both predicates are still exercised on the SAME literal token.
    @org.junit.jupiter.api.Test
    void bothPredicatesRejectTheSpaceBearingToken() {
        String token = "C RESOURCES";
        assertThat(LexicalGate.isDistinctiveJoinToken(token)).isFalse();
        assertThat(JavaDistinctiveLiteralPredicate.isDistinctiveJoinToken(token)).isFalse();
    }

    @org.junit.jupiter.api.Test
    void fullTokenMatrixYieldsIdenticalVerdictsAcrossBothCopies() {
        record Case(String token, boolean expected) {
        }
        List<Case> matrix = List.of(
                new Case("C_RESOURCES_READBYID", true),
                new Case("db.vfs.driver", true),
                new Case("true", false),
                new Case("false", false),
                new Case("yes", false),
                new Case("no", false),
                new Case("on", false),
                new Case("off", false),
                new Case("default", false),
                new Case("auto", false),
                new Case("null", false),
                new Case("1024m", false),
                new Case("30s", false),
                new Case("42", false),
                new Case("id", false),
                new Case("SELECT", false),
                new Case("C RESOURCES", false),
                new Case("resource", false));
        for (Case c : matrix) {
            boolean gateVerdict = LexicalGate.isDistinctiveJoinToken(c.token());
            boolean javaSourceVerdict = JavaDistinctiveLiteralPredicate.isDistinctiveJoinToken(c.token());
            assertThat(gateVerdict).as("LexicalGate verdict for '%s'", c.token()).isEqualTo(c.expected());
            assertThat(javaSourceVerdict).as("JavaDistinctiveLiteralPredicate verdict for '%s'", c.token())
                    .isEqualTo(c.expected());
            assertThat(gateVerdict).as("parity for '%s'", c.token()).isEqualTo(javaSourceVerdict);
        }
    }
}
