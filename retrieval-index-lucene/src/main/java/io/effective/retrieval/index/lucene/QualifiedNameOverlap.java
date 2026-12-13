package io.effective.retrieval.index.lucene;

import java.util.Locale;

/**
 * Feature 520 (FR-002): how much of a written dotted name a stored qualified name shares, counted in whole segments
 * from each end. A segment is a piece of the root-locale lowercase string between dots ({@code split("\\.", -1)},
 * so an empty piece still counts); the comparison is case-insensitive, as 514's dotted-name rule is.
 *
 * <p>A member's stored qualified name ends in {@code #member} or {@code #member(…)}, so its last segment never equals
 * a written type name's last segment: members sort behind the type a dotted name names, with no kind list.
 *
 * <p>Feature 521 compares a member's owner ({@link #owner(String)}) with the owner a member name was written under.
 *
 * @since 520
 */
final class QualifiedNameOverlap {

    private QualifiedNameOverlap() {
    }

    /** Trailing segments shared; 0 when either side is null or blank. */
    static int sharedSuffix(String stored, String written) {
        String[] s = segments(stored);
        String[] w = segments(written);
        int n = 0;
        while (n < s.length && n < w.length && s[s.length - 1 - n].equals(w[w.length - 1 - n])) {
            n++;
        }
        return n;
    }

    /** Leading segments shared; 0 when either side is null or blank. */
    static int sharedPrefix(String stored, String written) {
        String[] s = segments(stored);
        String[] w = segments(written);
        int n = 0;
        while (n < s.length && n < w.length && s[n].equals(w[n])) {
            n++;
        }
        return n;
    }

    /**
     * Feature 521 (FR-001): the owner part of a stored qualified name. A member's owner is everything before the first
     * {@code #} (a dotted parameter list after it never moves the cut); any other name's owner is everything before
     * its last {@code .}; a name with neither, or with no text, has the empty owner, which shares nothing.
     *
     * @since 521
     */
    static String owner(String qualifiedName) {
        if (qualifiedName == null || qualifiedName.isBlank()) {
            return "";
        }
        int hash = qualifiedName.indexOf('#');
        if (hash >= 0) {
            return qualifiedName.substring(0, hash);
        }
        int dot = qualifiedName.lastIndexOf('.');
        return dot >= 0 ? qualifiedName.substring(0, dot) : "";
    }

    private static String[] segments(String name) {
        if (name == null || name.isBlank()) {
            return new String[0];
        }
        return name.toLowerCase(Locale.ROOT).split("\\.", -1);
    }
}
