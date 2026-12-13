package io.effective.retrieval.core.api.text;

/**
 * Feature 496 (plan D5, research R5): the ONE edit distance behind "did you mean" answers, shared by
 * {@code resolve_symbol}'s near misses (feature 317) and {@code check_facts} candidates.
 *
 * <p>It is the optimal string alignment distance: Damerau-Levenshtein restricted to adjacent transpositions, with no
 * substring edited twice. That is the metric Lucene's {@code FuzzyQuery} accepts against, which is why 317 chose it.
 * It compares characters exactly; callers lowercase both sides with {@code Locale.ROOT} first, as 317 does.
 *
 * <p>It lives in core-api because both {@code retrieval-index-lucene} and {@code retrieval-core-runtime} depend on
 * core-api and core-api depends on nothing, so neither caller keeps a second copy that could drift.
 */
public final class EditDistance {

    private EditDistance() {
    }

    /** The optimal string alignment distance between {@code a} and {@code b} (317's body, moved verbatim). */
    public static int osa(String a, String b) {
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

    /**
     * {@code min(osa(a, b), max + 1)}, computed with early exit: lengths further apart than {@code max} return at
     * once, and the scan stops as soon as a whole row (and the row before it, which a transposition can still reach
     * back to) exceeds {@code max}. Used to filter tens of thousands of names per claim.
     */
    public static int osaWithin(String a, String b, int max) {
        if (max < 0) {
            throw new IllegalArgumentException("max must be >= 0 (was " + max + ")");
        }
        int lenA = a.length();
        int lenB = b.length();
        if (Math.abs(lenA - lenB) > max) {
            return max + 1;
        }
        int[] twoBack = new int[lenB + 1];
        int[] previous = new int[lenB + 1];
        int[] current = new int[lenB + 1];
        for (int j = 0; j <= lenB; j++) {
            previous[j] = j;
        }
        int previousRowMin = 0;
        for (int i = 1; i <= lenA; i++) {
            current[0] = i;
            int rowMin = current[0];
            for (int j = 1; j <= lenB; j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                int best = Math.min(Math.min(previous[j] + 1, current[j - 1] + 1), previous[j - 1] + cost);
                if (i > 1 && j > 1 && a.charAt(i - 1) == b.charAt(j - 2) && a.charAt(i - 2) == b.charAt(j - 1)) {
                    best = Math.min(best, twoBack[j - 2] + 1);
                }
                current[j] = best;
                rowMin = Math.min(rowMin, best);
            }
            // Every later cell is >= the min of this row or (via a transposition) the row before it.
            if (rowMin > max && previousRowMin > max) {
                return max + 1;
            }
            previousRowMin = rowMin;
            int[] recycled = twoBack;
            twoBack = previous;
            previous = current;
            current = recycled;
        }
        return Math.min(previous[lenB], max + 1);
    }
}
