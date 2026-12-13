package io.effective.retrieval.core.api.model.structural;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Feature 272 — the SINGLE normative definition of {@code kind}-glob semantics, shared by the
 * core-runtime validator and the index-lucene compiler so the two can never drift (FR-008/FR-010a;
 * pre-impl D4). A {@code kind} leaf's glob is matched against the FULL registered artifact-kind set
 * ({@code SchemaRegistry.artifactKinds()}), NOT only kinds that carry structural-attribute
 * declarations. The conjunctive kind-context is the INTERSECTION of the per-leaf expansions; an empty
 * intersection of conjunctively-bound {@code kind} leaves is a contradiction.
 *
 * <p>Glob semantics match the leaf-value glob: {@code *} = any run (including empty), {@code ?} =
 * exactly one character, case-sensitive — the same Lucene {@code WildcardQuery} grammar.
 */
public final class KindGlobs {

    private KindGlobs() {
    }

    /** Whether {@code glob} contains a {@code *} or {@code ?} metacharacter. */
    public static boolean hasMetacharacter(String glob) {
        return glob != null && (glob.indexOf('*') >= 0 || glob.indexOf('?') >= 0);
    }

    /**
     * The registered kinds matching a single {@code kind} leaf glob (deterministic iteration order
     * preserved from {@code registeredKinds}). A literal (no-metachar) glob matches at most one kind.
     */
    public static Set<String> expand(String glob, Set<String> registeredKinds) {
        Set<String> matched = new LinkedHashSet<>();
        if (registeredKinds == null) {
            return matched;
        }
        String safe = glob == null ? "" : glob;
        for (String kind : registeredKinds) {
            if (matches(safe, kind)) {
                matched.add(kind);
            }
        }
        return matched;
    }

    /**
     * The conjunctive kind-context: the INTERSECTION over {@code registeredKinds} of every glob in
     * {@code conjunctiveKindGlobs} (FR-008/FR-010a). An empty {@code conjunctiveKindGlobs} returns the
     * empty set, signalling "no conjunctive kind bound" — distinct from a contradiction (a non-empty
     * glob list whose intersection is empty), which the caller detects by {@code globs non-empty &&
     * result empty}.
     */
    public static Set<String> intersect(java.util.List<String> conjunctiveKindGlobs, Set<String> registeredKinds) {
        if (conjunctiveKindGlobs == null || conjunctiveKindGlobs.isEmpty()) {
            return new LinkedHashSet<>();
        }
        Set<String> acc = null;
        for (String glob : conjunctiveKindGlobs) {
            Set<String> expansion = expand(glob, registeredKinds);
            if (acc == null) {
                acc = new LinkedHashSet<>(expansion);
            } else {
                acc.retainAll(expansion);
            }
        }
        return acc == null ? new LinkedHashSet<>() : acc;
    }

    /** Whether a single literal/glob matches a concrete kind under {@code *}/{@code ?} semantics. */
    public static boolean matches(String glob, String kind) {
        if (kind == null) {
            return false;
        }
        String safe = glob == null ? "" : glob;
        if (!hasMetacharacter(safe)) {
            return safe.equals(kind);
        }
        return globMatch(safe, 0, kind, 0);
    }

    // Iterative-friendly recursive glob matcher (kinds are short, so recursion depth is tiny).
    private static boolean globMatch(String pattern, int pi, String text, int ti) {
        while (pi < pattern.length()) {
            char pc = pattern.charAt(pi);
            if (pc == '*') {
                // Collapse consecutive '*' and try to match the remainder at every suffix.
                while (pi < pattern.length() && pattern.charAt(pi) == '*') {
                    pi++;
                }
                if (pi == pattern.length()) {
                    return true;
                }
                for (int t = ti; t <= text.length(); t++) {
                    if (globMatch(pattern, pi, text, t)) {
                        return true;
                    }
                }
                return false;
            } else if (pc == '?') {
                if (ti >= text.length()) {
                    return false;
                }
                pi++;
                ti++;
            } else {
                if (ti >= text.length() || text.charAt(ti) != pc) {
                    return false;
                }
                pi++;
                ti++;
            }
        }
        return ti == text.length();
    }
}
