package io.effective.retrieval.core.api.text;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Feature 496 (T003; plan D5, research R5): the one edit distance shared by {@code resolve_symbol}'s near misses
 * (feature 317) and {@code check_facts} candidates. It is optimal string alignment, NOT unrestricted
 * Damerau-Levenshtein and NOT plain Levenshtein: an adjacent transposition costs 1, and no substring is edited twice.
 */
class EditDistanceTest {

    @Test
    void exactDistancesForEachEditKind() {
        assertThat(EditDistance.osa("", "")).isZero();
        assertThat(EditDistance.osa("", "abc")).isEqualTo(3);
        assertThat(EditDistance.osa("abc", "")).isEqualTo(3);
        assertThat(EditDistance.osa("savepatient", "savepatient")).isZero();
        assertThat(EditDistance.osa("savepatient", "savepatinet")).as("adjacent transposition").isEqualTo(1);
        assertThat(EditDistance.osa("savepatient", "savepatientt")).as("insertion").isEqualTo(1);
        assertThat(EditDistance.osa("savepatient", "savepatint")).as("deletion").isEqualTo(1);
        assertThat(EditDistance.osa("savepatient", "savepatiant")).as("substitution").isEqualTo(1);
        assertThat(EditDistance.osa("ab", "ba")).isEqualTo(1);
        // OSA, not unrestricted Damerau: "ca" -> "abc" is 3 under OSA (2 under unrestricted Damerau).
        assertThat(EditDistance.osa("ca", "abc")).isEqualTo(3);
        // Case is compared exactly: callers lowercase first.
        assertThat(EditDistance.osa("Patient", "patient")).isEqualTo(1);
    }

    @Test
    void theBoundedVariantEqualsTheFullDistanceCappedAtMaxPlusOne() {
        Random random = new Random(496);
        for (int i = 0; i < 2_000; i++) {
            String a = randomWord(random);
            String b = random.nextInt(3) == 0 ? randomWord(random) : mutate(random, a, 1 + random.nextInt(3));
            int full = EditDistance.osa(a, b);
            for (int k = 0; k <= 3; k++) {
                assertThat(EditDistance.osaWithin(a, b, k)).as("%s vs %s at k=%d", a, b, k)
                        .isEqualTo(Math.min(full, k + 1));
            }
        }
    }

    @Test
    void theSharedFunctionIsFeature317sFunction() {
        Random random = new Random(317);
        for (int i = 0; i < 2_000; i++) {
            String a = randomWord(random);
            String b = mutate(random, a, random.nextInt(4));
            assertThat(EditDistance.osa(a, b)).as("%s vs %s", a, b).isEqualTo(reference317(a, b));
        }
    }

    @Test
    void aNegativeBoundIsRejected() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> EditDistance.osaWithin("a", "a", -1))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("max must be >= 0 (was -1)");
    }

    @Test
    void lengthsFurtherApartThanTheBoundShortCircuit() {
        assertThat(EditDistance.osaWithin("abcdefgh", "ab", 2)).isEqualTo(3);
        assertThat(EditDistance.osaWithin("", "abc", 2)).isEqualTo(3);
        assertThat(EditDistance.osaWithin("", "ab", 2)).isEqualTo(2);
    }

    /** Verbatim copy of {@code LuceneArtifactSearch.damerauLevenshtein} at merge-base b564a7394 (317). */
    private static int reference317(String a, String b) {
        int lenA = a.length();
        int lenB = b.length();
        int[][] distance = new int[lenA + 1][lenB + 1];
        for (int i = 0; i <= lenA; i++) {
            distance[i][0] = i;
        }
        for (int j = 0; j <= lenB; j++) {
            distance[0][j] = j;
        }
        for (int i = 1; i <= lenA; i++) {
            for (int j = 1; j <= lenB; j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                int best = Math.min(
                        Math.min(distance[i - 1][j] + 1, distance[i][j - 1] + 1),
                        distance[i - 1][j - 1] + cost);
                if (i > 1 && j > 1
                        && a.charAt(i - 1) == b.charAt(j - 2)
                        && a.charAt(i - 2) == b.charAt(j - 1)) {
                    best = Math.min(best, distance[i - 2][j - 2] + 1);
                }
                distance[i][j] = best;
            }
        }
        return distance[lenA][lenB];
    }

    private static String randomWord(Random random) {
        int length = random.nextInt(14);
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < length; i++) {
            out.append((char) ('a' + random.nextInt(6)));
        }
        return out.toString();
    }

    private static String mutate(Random random, String word, int edits) {
        StringBuilder out = new StringBuilder(word);
        for (int e = 0; e < edits; e++) {
            int kind = random.nextInt(4);
            int n = out.length();
            if (kind == 0 && n >= 2) {
                int i = random.nextInt(n - 1);
                char c = out.charAt(i);
                out.setCharAt(i, out.charAt(i + 1));
                out.setCharAt(i + 1, c);
            } else if (kind == 1) {
                out.insert(random.nextInt(n + 1), (char) ('a' + random.nextInt(6)));
            } else if (kind == 2 && n >= 1) {
                out.deleteCharAt(random.nextInt(n));
            } else if (n >= 1) {
                out.setCharAt(random.nextInt(n), (char) ('a' + random.nextInt(6)));
            }
        }
        return out.toString();
    }
}
