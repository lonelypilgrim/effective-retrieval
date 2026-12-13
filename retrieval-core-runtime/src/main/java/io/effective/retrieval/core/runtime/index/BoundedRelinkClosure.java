package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.plugin.ResolutionKeyDeriver;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;

/**
 * Feature 163 (FR-001/FR-002/FR-006, D2/D5): computes the resolution-aware closure for the bounded
 * re-link, or a conservative {@link Fallback} when the affected-key set cannot be derived
 * completely-and-tightly.
 *
 * <p>The closure is {@code Δ ∪ ⋃ emittersOf(affectedKeys)} where the affected keys are the resolution
 * keys whose cardinality the change set adds, removes, or flips — derived from the changed file's PRIOR
 * (cached) artifacts and its FRESH artifacts via the plugin's {@link ResolutionKeyDeriver} (so the
 * derived key strings byte-match the captured ones, RISK-3). Files outside the closure reload their raw
 * links from the cache; the union is re-resolved against the full artifact union, so the post-resolution
 * link set is byte-identical to re-link-all (FR-003), PROVIDED the closure contains every file whose
 * resolution could change.
 *
 * <p>The v1 engaged path is a single-file MODIFY (162 INCREMENTAL branch): Δ is one file B, present last
 * run (its cached entry is non-null). Any case the indexes cannot bound tightly routes to {@link Fallback}
 * (FR-006): (a) an added type whose simple name COLLIDES with an existing type; (b) an interface
 * implementor-count change on an ambiguous (multi-type) interface simple name; (c) a change that EMPTIES
 * or FIRST-POPULATES a package (the C3 diagnostic flip, not covered by a type-fqn key); (d) any otherwise
 * uncertain derivation (fail closed).
 */
public final class BoundedRelinkClosure {

    /** A resolution-input prefix for the package-presence derivation (C3 — kept here, not a key). */
    private static final String TYPE_KEY_PREFIX = "type:";

    public sealed interface Decision permits Closure, Fallback {
    }

    /** A tight closure: the files the bounded extractor must re-parse this run (sorted, FR-007). */
    public record Closure(SortedSet<String> files) implements Decision {
        public Closure {
            files = java.util.Collections.unmodifiableSortedSet(new TreeSet<>(files == null ? Set.of() : files));
        }
    }

    /** The conservative fallback: re-parse ALL running files this run, with a NAMED reason (FR-006). */
    public record Fallback(String reason) implements Decision {
    }

    /** The stable FR-006 fallback reason codes (named diagnostics harvestable by the oracle tests). */
    public static final String REASON_COLLIDING_SIMPLE_NAME = "colliding_added_simple_name";
    public static final String REASON_UNLOCALIZABLE_IMPLEMENTOR = "unlocalizable_implementor_count";
    public static final String REASON_PACKAGE_CARDINALITY = "package_empty_or_first_populated";
    public static final String REASON_UNCERTAIN = "uncertain_affected_key_derivation";

    private BoundedRelinkClosure() {
    }

    /**
     * Decides the bounded-relink action for a single-file-MODIFY change set.
     *
     * @param changedFiles the change set's added∪modified files (v1: exactly one modified file B)
     * @param cachedArtifactsByFile prior cached artifacts per relpath (B's prior state)
     * @param freshArtifactsByFile fresh artifacts per relpath for the CHANGED files (B re-extracted)
     * @param freshUnion the full post-reload artifact union (for project-wide cardinality checks)
     * @param index the persisted resolution-key reverse index (from the prior re-link-all pass)
     * @param deriver the plugin's resolution-key deriver (key parity with the capture side)
     */
    public static Decision decide(
            Set<String> changedFiles,
            Map<String, List<Artifact>> cachedArtifactsByFile,
            Map<String, List<Artifact>> freshArtifactsByFile,
            List<Artifact> freshUnion,
            ResolutionKeyIndex index,
            ResolutionKeyDeriver deriver) {
        if (changedFiles == null || changedFiles.isEmpty() || deriver == null || index == null) {
            return new Fallback(REASON_UNCERTAIN);
        }

        Set<String> affectedKeys = new LinkedHashSet<>();
        for (String file : changedFiles) {
            List<Artifact> prior = cachedArtifactsByFile.getOrDefault(file, null);
            List<Artifact> fresh = freshArtifactsByFile.getOrDefault(file, List.of());
            if (prior == null) {
                // A MODIFY's file existed last run; an absent cache entry means add/uncertain → fail closed.
                return new Fallback(REASON_UNCERTAIN);
            }
            // Key MULTISETS (count per key) — NOT just presence: adding a 2nd same-arity overload produces
            // the SAME method:T#m#N key a 2nd time (the key SET is unchanged) but the bucket cardinality
            // flips 1→2, which is exactly what flips an unchanged caller EXACT↔CLASS_FALLBACK. So the
            // affected keys are those whose COUNT differs between prior and fresh (incl. 0↔n).
            Map<String, Integer> priorCounts = deriveKeyCounts(prior, deriver);
            Map<String, Integer> freshCounts = deriveKeyCounts(fresh, deriver);
            Set<String> priorKeys = priorCounts.keySet();
            Set<String> freshKeys = freshCounts.keySet();
            Set<String> allKeys = new LinkedHashSet<>(priorKeys);
            allKeys.addAll(freshKeys);
            for (String key : allKeys) {
                if (!priorCounts.getOrDefault(key, 0).equals(freshCounts.getOrDefault(key, 0))) {
                    affectedKeys.add(key);
                }
            }

            // --- FR-006 conservative-fallback triggers (detected from Δ + the union, no re-parse) ---
            Fallback fallback = fallbackForChange(file, priorKeys, freshKeys, freshUnion, cachedArtifactsByFile,
                    freshArtifactsByFile);
            if (fallback != null) {
                return fallback;
            }
        }

        SortedSet<String> closure = new TreeSet<>(changedFiles);
        for (String key : affectedKeys) {
            closure.addAll(index.emittersOf(key));
        }
        return new Closure(closure);
    }

    /**
     * The key MULTISET a file's artifacts contribute: how many artifacts contribute each key. Two arity-1
     * overloads each contribute {@code method:T#m#1}, so its count is 2 — a 1→2 flip the caller sees as
     * EXACT↔CLASS_FALLBACK that a presence-only diff would miss.
     */
    private static Map<String, Integer> deriveKeyCounts(List<Artifact> artifacts, ResolutionKeyDeriver deriver) {
        Map<String, Integer> counts = new java.util.LinkedHashMap<>();
        for (Artifact artifact : artifacts) {
            for (String key : deriver.keysAffectedBy(artifact)) {
                counts.merge(key, 1, Integer::sum);
            }
        }
        return counts;
    }

    private static Set<String> symmetricDifference(Set<String> a, Set<String> b) {
        Set<String> diff = new LinkedHashSet<>(a);
        diff.removeAll(b);
        Set<String> bOnly = new LinkedHashSet<>(b);
        bOnly.removeAll(a);
        diff.addAll(bOnly);
        return diff;
    }

    /**
     * The FR-006 triggers for one changed file. Returns a {@link Fallback} when the change cannot be
     * bounded tightly, else null (the tight closure handles it).
     */
    private static Fallback fallbackForChange(
            String file,
            Set<String> priorKeys,
            Set<String> freshKeys,
            List<Artifact> freshUnion,
            Map<String, List<Artifact>> cachedArtifactsByFile,
            Map<String, List<Artifact>> freshArtifactsByFile) {
        // Added type keys (a type:<fqn> present fresh but not prior) — the candidates for the collision +
        // package-first-populate checks. Removed type keys feed the package-emptying check.
        Set<String> addedTypeKeys = typeKeysOnlyIn(freshKeys, priorKeys);
        Set<String> removedTypeKeys = typeKeysOnlyIn(priorKeys, freshKeys);

        // (a) colliding added simple-name: a newly-added type whose SIMPLE name is shared by ≥2 types in
        // the fresh union (the typesBySimpleName cardinality can flip files the tight key set can't bound).
        for (String addedType : addedTypeKeys) {
            String simple = simpleNameOfTypeKey(addedType);
            long count = unionSimpleNameCount(freshUnion, simple);
            if (count > 1) {
                return new Fallback(REASON_COLLIDING_SIMPLE_NAME);
            }
        }

        // (b) unlocalizable implementor-count: an iface: key changed AND that interface simple name maps to
        // >1 type in the union (the soundness gate can't bind one FQN to the simple-name entry).
        Set<String> changedIfaceKeys = new LinkedHashSet<>(symmetricDifference(
                onlyPrefixed(priorKeys, "iface:"), onlyPrefixed(freshKeys, "iface:")));
        for (String ifaceKey : changedIfaceKeys) {
            String simple = ifaceKey.substring("iface:".length());
            if (unionSimpleNameCount(freshUnion, simple) > 1) {
                return new Fallback(REASON_UNLOCALIZABLE_IMPLEMENTOR);
            }
        }

        // (c) package emptying / first-populating: the change removes the LAST type of a package or adds the
        // FIRST type of a package. A's reference to an unresolvable p.X consults type("p.X") (absent), NOT
        // the removed type's fqn, so the type-fqn key does not pull A in → conservative fallback. The
        // freshUnion already reflects the post-reload state (B re-extracted, the rest reloaded), so the
        // package's surviving count is read directly off it.
        for (String removedType : removedTypeKeys) {
            String pkg = packageOfTypeKey(removedType);
            if (pkg != null && !unionHasPackage(freshUnion, pkg)) {
                return new Fallback(REASON_PACKAGE_CARDINALITY);
            }
        }
        for (String addedType : addedTypeKeys) {
            String pkg = packageOfTypeKey(addedType);
            if (pkg != null && unionPackageCount(freshUnion, pkg) == 1) {
                return new Fallback(REASON_PACKAGE_CARDINALITY);
            }
        }
        return null;
    }

    private static Set<String> typeKeysOnlyIn(Set<String> source, Set<String> other) {
        Set<String> out = new LinkedHashSet<>();
        for (String key : source) {
            if (key.startsWith(TYPE_KEY_PREFIX) && !other.contains(key)) {
                out.add(key);
            }
        }
        return out;
    }

    private static Set<String> onlyPrefixed(Set<String> keys, String prefix) {
        Set<String> out = new LinkedHashSet<>();
        for (String key : keys) {
            if (key.startsWith(prefix)) {
                out.add(key);
            }
        }
        return out;
    }

    private static String simpleNameOfTypeKey(String typeKey) {
        String fqn = typeKey.substring(TYPE_KEY_PREFIX.length());
        int dot = fqn.lastIndexOf('.');
        return dot < 0 ? fqn : fqn.substring(dot + 1);
    }

    private static String packageOfTypeKey(String typeKey) {
        String fqn = typeKey.substring(TYPE_KEY_PREFIX.length());
        int dot = fqn.lastIndexOf('.');
        return dot <= 0 ? null : fqn.substring(0, dot);
    }

    /** How many types in the union have the given SIMPLE name. */
    private static long unionSimpleNameCount(List<Artifact> union, String simple) {
        return union.stream().filter(BoundedRelinkClosure::isType)
                .filter(a -> simple.equals(simpleNameOf(a.qualifiedName())))
                .count();
    }

    private static long unionPackageCount(List<Artifact> union, String pkg) {
        return union.stream().filter(BoundedRelinkClosure::isType)
                .filter(a -> pkg.equals(packageOf(a.qualifiedName())))
                .count();
    }

    private static boolean unionHasPackage(List<Artifact> union, String pkg) {
        return unionPackageCount(union, pkg) > 0;
    }

    private static boolean isType(Artifact a) {
        String kind = a.kind();
        return kind != null && kind.startsWith("java.")
                && (kind.equals("java.class") || kind.equals("java.interface") || kind.equals("java.enum")
                || kind.equals("java.record") || kind.equals("java.annotation"));
    }

    private static String simpleNameOf(String qualifiedName) {
        String fqn = eraseGenerics(qualifiedName);
        int dot = fqn.lastIndexOf('.');
        return dot < 0 ? fqn : fqn.substring(dot + 1);
    }

    private static String packageOf(String qualifiedName) {
        String fqn = eraseGenerics(qualifiedName);
        int dot = fqn.lastIndexOf('.');
        return dot <= 0 ? null : fqn.substring(0, dot);
    }

    private static String eraseGenerics(String type) {
        if (type == null) {
            return "";
        }
        int lt = type.indexOf('<');
        return (lt < 0 ? type : type.substring(0, lt)).trim();
    }
}
