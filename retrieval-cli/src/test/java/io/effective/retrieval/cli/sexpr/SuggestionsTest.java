package io.effective.retrieval.cli.sexpr;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 184 (FR-016): the deterministic nearest-match suggestion helper. A single strictly-nearest
 * candidate within edit distance 2 is named; ties or distance &gt; 2 fall back to the sorted valid set.
 */
class SuggestionsTest {

    @Test
    void levenshteinComputesExactEditDistance() {
        assertThat(Suggestions.levenshtein("find", "find")).isZero();
        assertThat(Suggestions.levenshtein("fnd", "find")).isEqualTo(1);
        assertThat(Suggestions.levenshtein("FIND", "find")).isEqualTo(4);
        assertThat(Suggestions.levenshtein("kindz", "kind")).isEqualTo(1);
        assertThat(Suggestions.levenshtein("", "find")).isEqualTo(4);
    }

    @Test
    void namesSingleNearestWithinDistanceTwo() {
        assertThat(Suggestions.nearestOrList("fnd", List.of("find", "trace", "risk"), "valid ops"))
                .isEqualTo("did you mean `find`?");
        assertThat(Suggestions.nearestOrList("fin", List.of("find", "trace"), "valid ops"))
                .isEqualTo("did you mean `find`?");
    }

    @Test
    void listsSortedSetWhenFarFromAny() {
        assertThat(Suggestions.nearestOrList("zzzzzzz", List.of("find", "trace", "risk"), "valid ops"))
                .isEqualTo("valid ops: find, risk, trace");
    }

    @Test
    void listsSortedSetOnTie() {
        // "ab" is distance 1 from both "aa" and "bb" — a tie → list, not a guess.
        assertThat(Suggestions.nearestOrList("ab", List.of("aa", "bb"), "valid"))
                .isEqualTo("valid: aa, bb");
    }

    @Test
    void sortedListIsAlphabetical() {
        assertThat(Suggestions.sortedList(List.of("target", "format", "depth")))
                .isEqualTo("depth, format, target");
    }
}
