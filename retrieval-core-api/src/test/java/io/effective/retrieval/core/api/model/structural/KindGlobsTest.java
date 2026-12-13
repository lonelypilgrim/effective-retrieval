package io.effective.retrieval.core.api.model.structural;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 272 — the shared kind-universe oracle ({@link KindGlobs}) that the core-runtime validator
 * and the index-lucene compiler BOTH consume, so they cannot drift (D4). Exact expansion/intersection
 * over a fixed registered-kind universe.
 */
class KindGlobsTest {

    private static final Set<String> REGISTERED = Set.of(
            "java.class", "java.interface", "java.method", "java.constructor", "config.property");

    @Test
    void hasMetacharacterDetectsStarAndQuestion() {
        assertThat(KindGlobs.hasMetacharacter("java.*")).isTrue();
        assertThat(KindGlobs.hasMetacharacter("java.met?od")).isTrue();
        assertThat(KindGlobs.hasMetacharacter("java.method")).isFalse();
    }

    @Test
    void literalMatchesExactlyOneKind() {
        assertThat(KindGlobs.expand("java.method", REGISTERED)).containsExactly("java.method");
        assertThat(KindGlobs.expand("java.nope", REGISTERED)).isEmpty();
    }

    @Test
    void starExpansionMatchesEveryJavaKindButNotConfig() {
        assertThat(KindGlobs.expand("java.*", REGISTERED))
                .containsExactlyInAnyOrder("java.class", "java.interface", "java.method", "java.constructor");
    }

    @Test
    void questionMarkMatchesExactlyOneCharacter() {
        // "java.c????" — 'java.c' + 4 chars: matches java.class (java.c+lass). NOT java.constructor.
        assertThat(KindGlobs.matches("java.c????", "java.class")).isTrue();
        assertThat(KindGlobs.matches("java.c????", "java.constructor")).isFalse();
    }

    @Test
    void intersectOfNarrowAndWideGlobIsTheNarrowKind() {
        assertThat(KindGlobs.intersect(List.of("java.method", "java.*"), REGISTERED))
                .containsExactly("java.method");
    }

    @Test
    void intersectOfDisjointKindsIsEmpty() {
        assertThat(KindGlobs.intersect(List.of("java.method", "java.class"), REGISTERED)).isEmpty();
    }

    @Test
    void emptyGlobListIntersectsToEmptyContext() {
        assertThat(KindGlobs.intersect(List.of(), REGISTERED)).isEmpty();
    }

    @Test
    void caseSensitiveMatching() {
        assertThat(KindGlobs.matches("Java.*", "java.method")).isFalse();
    }
}
