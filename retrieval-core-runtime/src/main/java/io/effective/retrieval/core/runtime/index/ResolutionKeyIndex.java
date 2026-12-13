package io.effective.retrieval.core.runtime.index;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Feature 163 (FR-002/FR-005, D2): a persisted reverse index keyed on the resolution INPUTS each file's
 * calls consulted — {@code opaque resolution key → the sorted set of files whose calls probed that key}.
 * It is BUILT and PERSISTED as a byproduct of the re-link-all (full) pass (when every file is parsed and
 * a {@code BOUNDED_RELINK_SAFE} extractor records its per-file probes), so it is COMPLETE by construction
 * for the files it covers.
 *
 * <p>It superseded feature 157's target-id reverse index, which feature 356 deleted as unread. That
 * one keyed on the link's TARGET id, which is INSUFFICIENT for a bounded relink — a sibling-induced
 * resolution flip leaves file A's target id unchanged, so an id-touch closure misses A entirely. This
 * index keys on the resolution INPUTS instead, so editing file B to add an overload / 2nd implementor /
 * 2nd same-simple-name type pulls every file that consulted the affected key into the closure. The two
 * were never overloads of one idea: a {@code type:}/{@code method:} key would collide with an artifact
 * id namespace, which is why they could not share a keyspace.
 *
 * <p>Deterministic: keys and emitter sets are sorted ({@link TreeMap}/{@link TreeSet}).
 */
public final class ResolutionKeyIndex {

    private final Map<String, SortedSet<String>> byKey;

    private ResolutionKeyIndex(Map<String, SortedSet<String>> byKey) {
        this.byKey = byKey;
    }

    /** Builds the index from the per-file consulted-key map (relpath → keys its calls probed). */
    public static ResolutionKeyIndex build(Map<String, ? extends Set<String>> consultedKeysByFile) {
        Map<String, SortedSet<String>> byKey = new TreeMap<>();
        if (consultedKeysByFile != null) {
            for (Map.Entry<String, ? extends Set<String>> entry : consultedKeysByFile.entrySet()) {
                String file = entry.getKey();
                if (file == null || entry.getValue() == null) {
                    continue;
                }
                for (String key : entry.getValue()) {
                    byKey.computeIfAbsent(key, ignored -> new TreeSet<>()).add(file);
                }
            }
        }
        return new ResolutionKeyIndex(byKey);
    }

    /** Rehydrates the index from its persisted form (key → emitting-file list). */
    public static ResolutionKeyIndex fromMap(Map<String, List<String>> persisted) {
        Map<String, SortedSet<String>> byKey = new TreeMap<>();
        if (persisted != null) {
            persisted.forEach((key, files) -> byKey.put(key, new TreeSet<>(files == null ? List.of() : files)));
        }
        return new ResolutionKeyIndex(byKey);
    }

    /** The set of files that consulted {@code key} (empty if none) — sorted, deterministic. */
    public Set<String> emittersOf(String key) {
        return byKey.getOrDefault(key, java.util.Collections.emptySortedSet());
    }

    /** The persisted form: a sorted map of key → sorted emitting-file list. */
    public Map<String, List<String>> asMap() {
        Map<String, List<String>> out = new TreeMap<>();
        byKey.forEach((key, files) -> out.put(key, List.copyOf(files)));
        return out;
    }

    public int size() {
        return byKey.size();
    }

    /**
     * Feature 163: inverts the index to {@code file → its sorted consulted keys}. Used to MERGE a bounded
     * run's freshly-captured closure-file keys with the prior keys of the non-closure files it did not
     * re-parse, keeping the persisted index complete.
     */
    public Map<String, SortedSet<String>> byFile() {
        Map<String, SortedSet<String>> out = new TreeMap<>();
        byKey.forEach((key, files) -> files.forEach(file ->
                out.computeIfAbsent(file, ignored -> new TreeSet<>()).add(key)));
        return out;
    }
}
