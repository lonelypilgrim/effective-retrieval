package io.effective.retrieval.mcp.trace;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 370 (FR-002c): four booleans computed from a value and recorded INSTEAD of it.
 *
 * <p>Each predicate is asserted both true and false on named inputs. A predicate that is only ever
 * asserted true is indistinguishable from one hard-coded to true, which is the constant-control
 * defect feature 360 shipped three times.
 */
class DerivedPredicatesTest {

    @Test
    void bareIdentifierIsIdentifierShapedAndNothingElse() {
        PredicateSet predicates = DerivedPredicates.of("savePatient");

        assertThat(predicates.matchesIdentifierGrammar()).isTrue();
        assertThat(predicates.containsPathSeparator()).isFalse();
        assertThat(predicates.containsGlobOrRegexMetacharacter()).isFalse();
        assertThat(predicates.isFullyQualifiedName()).isFalse();
    }

    @Test
    void aFullyQualifiedNameIsNotABareIdentifier() {
        // Deliberately exclusive: count (d) means "a BARE identifier arrived", not "anything
        // identifier-ish arrived". An FQN is a different question the agent is asking.
        PredicateSet predicates = DerivedPredicates.of("com.acme.PatientService");

        assertThat(predicates.isFullyQualifiedName()).isTrue();
        assertThat(predicates.matchesIdentifierGrammar()).isFalse();
        assertThat(predicates.containsPathSeparator()).isFalse();
    }

    @Test
    void aPathIsDetectedOnBothSeparators() {
        assertThat(DerivedPredicates.of("src/main/java/Foo.java").containsPathSeparator()).isTrue();
        assertThat(DerivedPredicates.of("src\\main\\java\\Foo.java").containsPathSeparator()).isTrue();
        assertThat(DerivedPredicates.of("savePatient").containsPathSeparator()).isFalse();
    }

    @Test
    void globAndRegexMetacharactersAreDetected() {
        assertThat(DerivedPredicates.of("**/*.java").containsGlobOrRegexMetacharacter()).isTrue();
        assertThat(DerivedPredicates.of("save.*Patient").containsGlobOrRegexMetacharacter()).isTrue();
        assertThat(DerivedPredicates.of("Foo[0-9]").containsGlobOrRegexMetacharacter()).isTrue();
        assertThat(DerivedPredicates.of("savePatient").containsGlobOrRegexMetacharacter()).isFalse();
    }

    @Test
    void identifierGrammarAcceptsUnderscoreAndDollarAndRejectsALeadingDigit() {
        assertThat(DerivedPredicates.of("_internal$Thing1").matchesIdentifierGrammar()).isTrue();
        assertThat(DerivedPredicates.of("1abc").matchesIdentifierGrammar()).isFalse();
        assertThat(DerivedPredicates.of("save patient").matchesIdentifierGrammar()).isFalse();
    }

    @Test
    void nonStringAndEmptyValuesYieldAllFalse() {
        PredicateSet fromNumber = DerivedPredicates.of(42);
        PredicateSet fromNull = DerivedPredicates.of(null);
        PredicateSet fromEmpty = DerivedPredicates.of("");

        for (PredicateSet predicates : new PredicateSet[] {fromNumber, fromNull, fromEmpty}) {
            assertThat(predicates.matchesIdentifierGrammar()).isFalse();
            assertThat(predicates.containsPathSeparator()).isFalse();
            assertThat(predicates.containsGlobOrRegexMetacharacter()).isFalse();
            assertThat(predicates.isFullyQualifiedName()).isFalse();
        }
    }

    @Test
    void onlyABoundedPrefixIsInspected() {
        // A path separator beyond the bound is not seen. Recorded as the deliberate trade it is:
        // an unbounded scan on the call path is what FR-002d forbids.
        String longIdentifier = "a".repeat(DerivedPredicates.MAX_PREFIX);

        assertThat(DerivedPredicates.of(longIdentifier + "/tail").containsPathSeparator()).isFalse();
        assertThat(DerivedPredicates.of("head/" + longIdentifier).containsPathSeparator()).isTrue();
    }

    @Test
    void aValueAtExactlyTheBoundIsStillClassified() {
        String exact = "a".repeat(DerivedPredicates.MAX_PREFIX);

        assertThat(DerivedPredicates.of(exact).matchesIdentifierGrammar()).isTrue();
    }
}
