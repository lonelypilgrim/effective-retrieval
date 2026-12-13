package io.effective.retrieval.core.api.model;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SequencedMap;
import java.util.StringJoiner;

/**
 * Flatten identity plus fields into the Lucene {@code searchableText} string.
 *
 * <p>Java-source artifacts store {@link Artifact#id()} as {@code searchableText} so the extract-time
 * list does not retain a second copy of every field value. {@link #indexed(Artifact)} rebuilds the
 * flatten at Lucene write using the feature-205 map-value order. Empty stored text stays empty
 * (054 snapshot drop).
 */
public final class SearchableText {
    private SearchableText() {
    }

    /**
     * Text to write to Lucene. Empty stored text is left empty. Stored text equal to
     * {@link Artifact#id()} is treated as a deferred flatten (identity is already on the artifact).
     */
    public static String indexed(Artifact artifact) {
        String stored = artifact.searchableText();
        if (stored == null || stored.isEmpty()) {
            return "";
        }
        if (stored.equals(artifact.id())) {
            return flatten(artifact);
        }
        return stored;
    }

    public static String flatten(Artifact artifact) {
        return flatten(artifact.id(), artifact.kind(), artifact.name(), artifact.qualifiedName(),
                artifact.fields());
    }

    public static String flatten(String id, String kind, String name, String qualifiedName,
            Map<String, Object> fields) {
        StringJoiner joiner = new StringJoiner(" ");
        joiner.add(id).add(kind).add(name).add(qualifiedName);
        flatten(joiner, stripPostExtractKeys(fields));
        return joiner.toString();
    }

    private static void flatten(StringJoiner joiner, Object value) {
        if (value == null) {
            return;
        }
        if (value instanceof Map<?, ?> map) {
            orderedValues(map).forEach(item -> flatten(joiner, item));
        } else if (value instanceof Iterable<?> iterable) {
            iterable.forEach(item -> flatten(joiner, item));
        } else {
            joiner.add(String.valueOf(value));
        }
    }

    /**
     * Keys written into {@code fields} AFTER extraction, which the deferred flatten must ignore so
     * that the text written to Lucene equals the text the extract-time flatten produced.
     *
     * <p>Getting this list wrong is silent: the flatten still runs, the index still builds, and the
     * BM25 text simply gains a token no pre-347 index had. Role assignment was the obvious writer and
     * the only one the source branch handled; two more were found by review, and both mutate
     * {@code fields} on the indexing path after the artifact exists —
     * {@code IndexingCoordinator} stamps {@code duplicateOccurrenceCount} on every dedup survivor,
     * and {@code ArtifactConflictResolver} rewrites {@code versionBand} /
     * {@code versionConfidence} / {@code frameworkDecisionId} on a version-conflict survivor. Both
     * corpora contain dedup survivors, so this was live, not theoretical.
     */
    private static final List<String> POST_EXTRACT_KEYS = List.of(
            ArchitecturalRole.FIELD, ArchitecturalRole.CLASSIFIER_FIELD, ArchitecturalRole.REASON_FIELD,
            "duplicateOccurrenceCount", "versionBand", "versionConfidence", "frameworkDecisionId");

    private static Map<String, Object> stripPostExtractKeys(Map<String, Object> fields) {
        if (fields == null || fields.isEmpty()) {
            return fields;
        }
        if (POST_EXTRACT_KEYS.stream().noneMatch(fields::containsKey)) {
            return fields;
        }
        Map<String, Object> copy = new LinkedHashMap<>(fields);
        POST_EXTRACT_KEYS.forEach(copy::remove);
        return copy;
    }

    /**
     * Returns a map's values in a deterministic, JVM-independent order so the flattened
     * {@code searchableText} bytes are byte-stable across processes and forced reindexes
     * (feature 205). Sequenced maps ({@link LinkedHashMap}, unmodifiable wrappers) keep
     * their iteration order; order-less maps (plain {@code HashMap} and JDK immutable
     * {@code Map.of} maps, whose iteration order is per-JVM hash-salted) have their values
     * emitted sorted by {@code String.valueOf(key)} — mirroring the serve-time
     * {@code MapOrderCanonicalizer} convention and the 173 hash-seed lesson. Emits map VALUES
     * only, never keys, so the token set is unchanged and only the order stabilizes.
     */
    static Iterable<?> orderedValues(Map<?, ?> map) {
        if (map instanceof SequencedMap) {
            return map.values();
        }
        List<Object> values = new ArrayList<>(map.size());
        map.entrySet().stream()
                .sorted(Comparator.comparing(entry -> String.valueOf(entry.getKey())))
                .forEach(entry -> values.add(entry.getValue()));
        return values;
    }
}
