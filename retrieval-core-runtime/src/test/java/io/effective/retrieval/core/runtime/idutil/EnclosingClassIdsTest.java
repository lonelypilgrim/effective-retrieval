package io.effective.retrieval.core.runtime.idutil;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 230 (O2 / FR-005, post-impl) — focused unit coverage for the shared container-derivation util
 * {@link EnclosingClassIds#enclosingClassFqn(String)} extracted from {@code RecommendTestsReadModel.declaringFqn}.
 * Asserts the EXACT output of each branch the pure/total parse takes: strip the kind prefix (everything up to
 * and including the first {@code ':'}), then drop the member suffix (everything from the first {@code '#'}).
 * Covers the untested {@code null} branch plus blank, no-colon, no-hash, and the canonical member id.
 */
class EnclosingClassIdsTest {

    /** The untested branch: a {@code null} id yields {@code null} (never throws). */
    @Test
    void nullIdYieldsNull() {
        assertThat(EnclosingClassIds.enclosingClassFqn(null)).isNull();
    }

    /** Blank id: no {@code ':'} (substring stays ""), no {@code '#'} → the empty string is returned as-is. */
    @Test
    void blankIdReturnsEmptyString() {
        assertThat(EnclosingClassIds.enclosingClassFqn("")).isEqualTo("");
    }

    /** No kind prefix and no member: the whole string is the enclosing class. */
    @Test
    void noColonIdReturnsWholeString() {
        assertThat(EnclosingClassIds.enclosingClassFqn("org.x.Foo")).isEqualTo("org.x.Foo");
    }

    /** A class id ({@code <kind>:<FQN>}, no {@code '#'}): the kind prefix is stripped, FQN returned as-is. */
    @Test
    void noHashIdReturnsClassFqnWithoutKindPrefix() {
        assertThat(EnclosingClassIds.enclosingClassFqn("java.class:org.x.Foo")).isEqualTo("org.x.Foo");
    }

    /** The canonical method id {@code <kind>:<FQN>#<member>} → the enclosing class FQN (no kind, no member). */
    @Test
    void canonicalMethodIdReturnsEnclosingClassFqn() {
        assertThat(EnclosingClassIds.enclosingClassFqn("java.method:org.x.Foo#bar(int,java.lang.String)"))
                .isEqualTo("org.x.Foo");
    }

    /** Only the FIRST {@code ':'} delimits the kind and only the FIRST {@code '#'} the member (defensive). */
    @Test
    void usesFirstColonAndFirstHashOnly() {
        assertThat(EnclosingClassIds.enclosingClassFqn("java.method:org.x.Foo#bar#baz"))
                .isEqualTo("org.x.Foo");
    }
}
