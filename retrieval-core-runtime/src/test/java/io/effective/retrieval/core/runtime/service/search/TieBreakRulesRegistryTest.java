package io.effective.retrieval.core.runtime.service.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 311 — {@code contracts/tie-break-rule.md} R1 (unknown names resolve) and R2 (the shipped
 * registry is immutable).
 *
 * <p>R2 exists because feature 310's second {@code diff} round found its sibling registry returning a
 * <b>mutable singleton</b>: one test calling {@code register()} could change how every later request
 * in the JVM resolved a strategy. The assertion here is not only that it throws, but that the message
 * names the supported alternative — an exception that says "no" without saying "do this instead" just
 * moves the confusion.
 */
class TieBreakRulesRegistryTest {

    @Test
    @DisplayName("the two shipped names are exactly the pinned strings, and the default is coupling")
    void shipsExactlyTwoPinnedRules() {
        assertThat(TieBreakRules.all()).extracting(TieBreakRule::name)
                .containsExactlyInAnyOrder("alphabetical", "subject-coupling");
        assertThat(TieBreakRules.DEFAULT_NAME).isEqualTo("subject-coupling");
        assertThat(AlphabeticalTieBreak.NAME).isEqualTo("alphabetical");
        assertThat(SubjectCouplingTieBreak.NAME).isEqualTo("subject-coupling");
    }

    @Test
    @DisplayName("known names resolve to their own rule")
    void resolvesKnownNames() {
        assertThat(TieBreakRules.resolve("alphabetical").name()).isEqualTo("alphabetical");
        assertThat(TieBreakRules.resolve("subject-coupling").name()).isEqualTo("subject-coupling");
        assertThat(TieBreakRules.resolve("  alphabetical  ").name()).isEqualTo("alphabetical");
    }

    @Test
    @DisplayName("null, blank and unrecognised names resolve to the default rather than failing")
    void unknownNamesFallBackAndNeverThrow() {
        // FR-011: a misspelled rule is a degraded-ordering problem, not a reason to fail an otherwise
        // valid retrieval. The diagnostic then reports the rule that RAN, so nobody is misled.
        assertThat(TieBreakRules.resolve(null).name()).isEqualTo("subject-coupling");
        assertThat(TieBreakRules.resolve("").name()).isEqualTo("subject-coupling");
        assertThat(TieBreakRules.resolve("   ").name()).isEqualTo("subject-coupling");
        assertThat(TieBreakRules.resolve("no-such-rule").name()).isEqualTo("subject-coupling");
        assertThat(TieBreakRules.resolve("ALPHABETICAL").name())
                .as("resolution is case-sensitive; a wrong-case name is simply unknown")
                .isEqualTo("subject-coupling");
    }

    @Test
    @DisplayName("registering on the shipped registry throws and names copyOfDefaults()")
    void shippedRegistryIsImmutable() {
        assertThatThrownBy(() -> TieBreakRules.shipped().register(new StubRule("mine")))
                .isInstanceOf(UnsupportedOperationException.class)
                .hasMessageContaining("copyOfDefaults")
                .hasMessageContaining("mine");

        // and production resolution is unchanged afterwards — the point of the guard
        assertThat(TieBreakRules.resolve("mine").name()).isEqualTo("subject-coupling");
        assertThat(TieBreakRules.all()).hasSize(2);
    }

    @Test
    @DisplayName("a copy accepts registration and does not leak into the shipped registry")
    void copyOfDefaultsIsMutableAndIsolated() {
        TieBreakRules copy = TieBreakRules.copyOfDefaults();
        copy.register(new StubRule("test-only"));

        assertThat(copy.get("test-only").name()).isEqualTo("test-only");
        assertThat(copy.get("alphabetical").name()).isEqualTo("alphabetical");

        // the shipped registry is untouched — no cross-test leakage
        assertThat(TieBreakRules.resolve("test-only").name()).isEqualTo("subject-coupling");
        assertThat(TieBreakRules.all()).hasSize(2);

        // and a second copy does not see the first copy's registration
        assertThat(TieBreakRules.copyOfDefaults().get("test-only").name()).isEqualTo("subject-coupling");
    }

    @Test
    @DisplayName("duplicate and blank registrations fail at registration, not at request time")
    void rejectsDuplicateAndBlankNames() {
        TieBreakRules copy = TieBreakRules.copyOfDefaults();

        assertThatThrownBy(() -> copy.register(new StubRule("alphabetical")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("already registered");
        assertThatThrownBy(() -> copy.register(new StubRule("  ")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("name is required");
    }

    /** A rule that only exists in test sources — the case a closed enum would make unselectable. */
    private record StubRule(String name) implements TieBreakRule {
        @Override
        public int compare(TieBreakCandidate a, TieBreakCandidate b) {
            return a.artifactId().compareTo(b.artifactId());
        }
    }
}
