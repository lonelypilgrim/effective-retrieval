package io.effective.retrieval.core.api.model;

import java.util.ArrayList;
import java.util.ConcurrentModificationException;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.SequencedMap;
import java.util.Set;

public record Artifact(
        String id,
        String kind,
        String module,
        String name,
        String qualifiedName,
        String summary,
        String searchableText,
        String sourceLocation,
        Map<String, Object> fields,
        String producer,
        String generationId,
        List<Evidence> evidence
) {
    public Artifact {
        id = required(id, "id");
        if (!id.contains(":")) {
            throw new IllegalArgumentException("id must include kind prefix");
        }
        kind = NamespacedName.requireValid(kind, "kind");
        if (!id.startsWith(kind + ":")) {
            throw new IllegalArgumentException("id kind prefix must match kind");
        }
        module = module == null || module.isBlank() ? "root" : module.trim();
        name = required(name, "name");
        summary = required(summary, "summary");
        searchableText = searchableText == null ? "" : searchableText;
        producer = required(producer, "producer");
        generationId = required(generationId, "generationId");
        fields = copyFields(fields);
        evidence = List.copyOf(Objects.requireNonNull(evidence, "evidence"));
        if (evidence.isEmpty()) {
            throw new IllegalArgumentException("artifact evidence is required");
        }
    }

    public static List<String> detectCollisions(List<Artifact> artifacts) {
        Set<String> seen = new HashSet<>();
        Set<String> duplicates = new java.util.TreeSet<>();
        for (Artifact artifact : artifacts) {
            if (!seen.add(artifact.id())) {
                duplicates.add(artifact.id());
            }
        }
        return new ArrayList<>(duplicates);
    }

    public Map<String, Object> searchableDocument() {
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("id", id);
        doc.put("kind", kind);
        doc.put("module", module);
        doc.put("name", name);
        doc.put("qualifiedName", qualifiedName);
        doc.put("summary", summary);
        doc.put("searchableText", searchableText);
        return doc;
    }

    private static String required(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + " is required");
        }
        return value.trim();
    }

    /**
     * Field maps are made ORDER-DETERMINISTIC at construction (features 205, 354 and 463). Sequenced
     * maps keep their encounter order inside a {@link CompactFieldMap}. An order-less map (a
     * {@code HashMap}, or a JDK {@code Map.of} map, whose iteration order is hash-salted per JVM) is
     * installed SORTED by {@code String.valueOf(key)} -- for String keys, exactly the order
     * {@code SearchableText.orderedValues} already emitted for it -- so a fresh flatten gives the same
     * bytes as before, and the fact cache, which writes a map in its iteration order, now writes and
     * reloads that sorted order instead of a salted one.
     *
     * <p>Feature 463 (ROADMAP #216): before this, a top-level order-less map went through
     * {@code Map.copyOf} and stayed salted, and NESTED maps were not copied at all. A reload hands
     * every map back as a sequenced {@code LinkedHashMap}, so the same artifact flattened sorted when
     * fresh and salted when reloaded. The live case was nested: every {@code jpa.entity}'s
     * {@code columns[]} and {@code relationships[]} elements are multi-key {@code Map.of} maps, and the
     * OpenMRS full-versus-incremental flatten differed on 82 of 107 entities. Nested values are
     * normalised copy-on-change: maps with fewer than two keys and lists whose elements did not change
     * are kept as they are. Nested maps keep accepting null values, as a {@code HashMap} did.
     */
    private static Map<String, Object> copyFields(Map<String, Object> fields) {
        if (fields == null || fields.isEmpty()) {
            return Map.of();
        }
        if (fields instanceof CompactFieldMap compact) {
            // Two calls in src/main forward an existing fields() map into a new Artifact, and both
            // land here. GraphSnapshotStore.canonicalArtifactBytes is the one that matters: it
            // builds a generationId-normalized copy purely to serialize it for a signature, and
            // SnapshotSignature.digest calls it for EVERY artifact on the persist path — so today
            // that is one full field-map copy per artifact per persist, on exactly the phase this
            // representation exists to shrink. IndexingCoordinator.applySummarize is the other, and
            // is narrow (only plugins that override summarize). Role assignment, the dedup rewrite
            // and ArtifactConflictResolver all build a fresh LinkedHashMap and never reach this
            // branch. Safe only because CompactFieldMap has no array-taking factory,
            // so no caller can hold a mutable reference to its backing store — and keyed on the
            // concrete type, so a reversed() view is treated as the foreign map it is. Its values
            // were normalised when it was built, and it is only ever built below.
            return compact;
        }
        // `Map.copyOf` REJECTS null keys and values; a plain LinkedHashMap copy did not, which
        // quietly made the same field content legal or illegal depending on which Map
        // implementation an extractor happened to use, and every JavaDeclarationArtifactFactory
        // map is a LinkedHashMap. A `fields.put(k, optional.orElse(null))` that used to fail
        // loudly at construction would have carried a null all the way into the snapshot.
        // CompactFieldMap.copyOf re-establishes that check, naming the offending key, and holds
        // the encounter order feature 205 depends on at 126.7 B per map against the wrapper's
        // measured 462.5 B (feature 354).
        //
        // The top level is normalised like any nested map. An unchanged sequenced map comes back as
        // itself and goes straight into CompactFieldMap.copyOf, whose size-versus-iterator guard then
        // sees the caller's map. A normalised copy hides that map from the guard, so its size is
        // checked here against the size the caller reported before the walk.
        int size = fields.size();
        @SuppressWarnings("unchecked")
        Map<String, Object> normalised = (Map<String, Object>) normalized(fields);
        if (normalised != fields && normalised.size() != size) {
            throw new ConcurrentModificationException(
                    "field map yielded " + normalised.size() + " entries but reported size " + size);
        }
        return CompactFieldMap.copyOf(normalised);
    }

    private static <K, V> List<Map.Entry<K, V>> sortedEntries(Map<K, V> map) {
        List<Map.Entry<K, V>> entries = new ArrayList<>(map.entrySet());
        // String.valueOf first: that is SearchableText's order for String keys. The key's class breaks
        // the cross-type tie it leaves (Integer 1 and String "1"). Two distinct keys of one class that
        // render alike still keep the source's order; JSON-shaped fields cannot hold them, because a
        // reload turns every key into a String.
        entries.sort(java.util.Comparator.<Map.Entry<K, V>, String>comparing(entry -> String.valueOf(entry.getKey()))
                .thenComparing(entry -> entry.getKey() == null ? "" : entry.getKey().getClass().getName()));
        return entries;
    }

    /** Copy-on-change: returns {@code value} itself unless an order-less multi-key map lies inside it. */
    private static Object normalized(Object value) {
        if (value instanceof Map<?, ?> map) {
            if (!(map instanceof SequencedMap) && map.size() > 1) {
                LinkedHashMap<Object, Object> sorted = new LinkedHashMap<>();
                for (Map.Entry<?, ?> entry : sortedEntries(map)) {
                    sorted.put(entry.getKey(), normalized(entry.getValue()));
                }
                return java.util.Collections.unmodifiableSequencedMap(sorted);
            }
            // Sequenced, or too small to have an order: copy lazily, from the first value that
            // changes. Each value is normalised exactly once; normalising it again to build the copy
            // would double the work at every level of nesting.
            LinkedHashMap<Object, Object> copy = null;
            int index = 0;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                Object inner = normalized(entry.getValue());
                if (copy == null && inner != entry.getValue()) {
                    copy = new LinkedHashMap<>();
                    int prior = 0;
                    for (Map.Entry<?, ?> earlier : map.entrySet()) {
                        if (prior++ == index) {
                            break;
                        }
                        copy.put(earlier.getKey(), earlier.getValue());
                    }
                }
                if (copy != null) {
                    copy.put(entry.getKey(), inner);
                }
                index++;
            }
            return copy == null ? value : java.util.Collections.unmodifiableSequencedMap(copy);
        }
        if (value instanceof List<?> list) {
            List<Object> copy = null;
            int index = 0;
            for (Object element : list) {
                Object inner = normalized(element);
                if (copy == null && inner != element) {
                    copy = new ArrayList<>(list.size());
                    copy.addAll(list.subList(0, index));
                }
                if (copy != null) {
                    copy.add(inner);
                }
                index++;
            }
            return copy == null ? value : java.util.Collections.unmodifiableList(copy);
        }
        return value;
    }
}
