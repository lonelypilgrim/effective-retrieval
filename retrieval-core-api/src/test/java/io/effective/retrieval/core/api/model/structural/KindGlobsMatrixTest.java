package io.effective.retrieval.core.api.model.structural;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Feature 272 — the {@link KindGlobs} glob-grammar oracle beyond the happy cases in {@code KindGlobsTest}:
 * the full {@code *}/{@code ?} positional matrix (prefix/suffix/infix/empty-run/consecutive-stars,
 * {@code ?} at every position and arity), plus {@link KindGlobs#expand}/{@link KindGlobs#intersect} edge
 * cases the existing suite does not cover (null/empty universe, single-kind universe, full-{@code *}
 * expansion, multi-glob narrowing chains). Each row asserts a DISTINCT grammar rule.
 */
class KindGlobsMatrixTest {

    private static final Set<String> REGISTERED = Set.of(
            "java.class", "java.interface", "java.enum", "java.method", "java.constructor", "config.property");

    // --- matches(): the * / ? positional grammar --------------------------------------------------

    static java.util.stream.Stream<Arguments> matchGrammar() {
        return java.util.stream.Stream.of(
                // prefix star
                Arguments.of("*.method", "java.method", true),
                Arguments.of("*.method", "config.property", false),
                // suffix star
                Arguments.of("java.*", "java.method", true),
                Arguments.of("java.*", "config.property", false),
                // infix star
                Arguments.of("ja*od", "java.method", true),
                Arguments.of("ja*od", "java.class", false),
                // a trailing star matches the EMPTY run (zero remaining chars)
                Arguments.of("java.method*", "java.method", true),
                // a leading star matches the empty run at the start
                Arguments.of("*java.method", "java.method", true),
                // multiple stars each match independent runs
                Arguments.of("*.*method", "java.method", true),
                Arguments.of("*a*a*", "java.class", true),
                // consecutive stars collapse to one (no extra char consumed)
                Arguments.of("java.**", "java.method", true),
                Arguments.of("ja**od", "java.method", true),
                // a bare star matches anything (but not different-text guard below)
                Arguments.of("*", "config.property", true),
                // ? matches exactly one char at the start
                Arguments.of("?ava.method", "java.method", true),
                // ? matches exactly one char in the middle
                Arguments.of("java?method", "java.method", true),
                // ? matches exactly one char at the end
                Arguments.of("java.metho?", "java.method", true),
                // ? does NOT match zero chars (arity is exactly one)
                Arguments.of("java.method?", "java.method", false),
                // ? does NOT match two chars
                Arguments.of("java.metho??", "java.method", false),
                // a literal (no metachar) requires an exact full-string equality, not a prefix
                Arguments.of("java.met", "java.method", false),
                // case sensitivity: lowercase glob must NOT match a capitalized value
                Arguments.of("java.*", "Java.method", false),
                Arguments.of("Java.*", "java.method", false),
                // a star plus a literal tail that does not occur -> no match
                Arguments.of("java.*X", "java.method", false));
    }

    @ParameterizedTest(name = "matches(\"{0}\", \"{1}\") == {2}")
    @MethodSource("matchGrammar")
    void matchesFollowsTheGlobGrammar(String glob, String kind, boolean expected) {
        assertThat(KindGlobs.matches(glob, kind)).isEqualTo(expected);
    }

    @Test
    void nullKindNeverMatchesEvenABareStar() {
        assertThat(KindGlobs.matches("*", null)).isFalse();
    }

    @Test
    void emptyGlobLiterallyMatchesOnlyTheEmptyString() {
        assertThat(KindGlobs.matches("", "")).isTrue();
        assertThat(KindGlobs.matches("", "java.method")).isFalse();
    }

    // --- hasMetacharacter() boundary --------------------------------------------------------------

    @ParameterizedTest
    @CsvSource({
            "java.method,false",
            "java.*,true",
            "java.met?od,true",
            "'',false"
    })
    void hasMetacharacterIsTrueOnlyForStarOrQuestion(String glob, boolean expected) {
        assertThat(KindGlobs.hasMetacharacter(glob)).isEqualTo(expected);
    }

    @Test
    void hasMetacharacterOnNullIsFalse() {
        assertThat(KindGlobs.hasMetacharacter(null)).isFalse();
    }

    // --- expand(): universe edge cases ------------------------------------------------------------

    @Test
    void expandOverANullUniverseIsEmpty() {
        assertThat(KindGlobs.expand("java.*", null)).isEmpty();
    }

    @Test
    void expandOverAnEmptyUniverseIsEmpty() {
        assertThat(KindGlobs.expand("java.*", Set.of())).isEmpty();
    }

    @Test
    void bareStarExpandsToTheEntireUniverse() {
        assertThat(KindGlobs.expand("*", REGISTERED)).containsExactlyInAnyOrderElementsOf(REGISTERED);
    }

    @Test
    void expandOverASingleKindUniverseMatchesOrMissesThatOneKind() {
        assertThat(KindGlobs.expand("java.*", Set.of("java.method"))).containsExactly("java.method");
        assertThat(KindGlobs.expand("config.*", Set.of("java.method"))).isEmpty();
    }

    @Test
    void questionMarkArityNarrowsTheExpansion() {
        // "java.????" = "java." + exactly 4 chars -> only java.enum (java.+enum) among registered kinds.
        assertThat(KindGlobs.expand("java.????", REGISTERED)).containsExactly("java.enum");
    }

    // --- intersect(): narrowing chains ------------------------------------------------------------

    @Test
    void intersectOverANullListIsEmpty() {
        assertThat(KindGlobs.intersect(null, REGISTERED)).isEmpty();
    }

    @Test
    void intersectOfThreeProgressivelyNarrowingGlobsKeepsTheCommonKind() {
        // java.* ∩ *.method ∩ java.method -> {java.method}.
        assertThat(KindGlobs.intersect(List.of("java.*", "*.method", "java.method"), REGISTERED))
                .containsExactly("java.method");
    }

    @Test
    void intersectOfTwoOverlappingGlobsKeepsBothSharedKinds() {
        // "java.c*" matches java.class + java.constructor; "java.co*" matches only java.constructor.
        assertThat(KindGlobs.intersect(List.of("java.c*", "*structor"), REGISTERED))
                .containsExactly("java.constructor");
    }

    @Test
    void intersectWithABareStarLeavesTheOtherGlobsUntouched() {
        assertThat(KindGlobs.intersect(List.of("*", "java.method"), REGISTERED)).containsExactly("java.method");
    }

    @Test
    void intersectOfDisjointConcreteKindsIsEmptyContradiction() {
        assertThat(KindGlobs.intersect(List.of("java.enum", "java.method"), REGISTERED)).isEmpty();
    }
}
