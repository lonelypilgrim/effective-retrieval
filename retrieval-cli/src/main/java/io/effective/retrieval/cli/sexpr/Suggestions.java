package io.effective.retrieval.cli.sexpr;

import java.util.Collection;
import java.util.List;
import java.util.TreeSet;

/**
 * Feature 184: deterministic nearest-match suggestions for {@code unknown_op}/{@code unknown_key}
 * (FR-016). Levenshtein distance to the frozen set: if the single nearest candidate has distance ≤ 2
 * AND is strictly closer than all others, name it; ties or distance &gt; 2 → the sorted valid set.
 */
public final class Suggestions {

    private Suggestions() {
    }

    /**
     * Returns {@code "did you mean `X`?"} when a single strictly-nearest candidate is within edit
     * distance 2; otherwise {@code label + ": " + sorted-comma-joined candidates}.
     */
    public static String nearestOrList(String token, Collection<String> candidates, String listLabel) {
        String best = null;
        int bestDist = Integer.MAX_VALUE;
        boolean tie = false;
        String lowerToken = token == null ? "" : token.toLowerCase(java.util.Locale.ROOT);
        for (String candidate : new TreeSet<>(candidates)) {
            // Case-insensitive distance so a pure case slip (e.g. `FIND` → `find`) suggests the canonical form.
            int d = levenshtein(lowerToken, candidate.toLowerCase(java.util.Locale.ROOT));
            if (d < bestDist) {
                bestDist = d;
                best = candidate;
                tie = false;
            } else if (d == bestDist) {
                tie = true;
            }
        }
        if (best != null && bestDist <= 2 && !tie) {
            return "did you mean `" + best + "`?";
        }
        String sorted = String.join(", ", new TreeSet<>(candidates));
        return listLabel + ": " + sorted;
    }

    /** The sorted comma-joined valid set (no nearest-match), for {@code key_not_allowed_for_op}. */
    public static String sortedList(Collection<String> candidates) {
        return String.join(", ", new TreeSet<>(candidates));
    }

    static int levenshtein(String a, String b) {
        int[] prev = new int[b.length() + 1];
        int[] curr = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) {
            prev[j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            curr[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                curr[j] = Math.min(Math.min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
            }
            int[] tmp = prev;
            prev = curr;
            curr = tmp;
        }
        return prev[b.length()];
    }

    static List<String> sortedOps() {
        return new java.util.ArrayList<>(new TreeSet<>(Layer1OpMap.OPS));
    }
}
