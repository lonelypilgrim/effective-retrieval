package io.effective.retrieval.core.api.model;

import java.util.Collection;
import java.util.ConcurrentModificationException;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.SequencedMap;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Feature 354. {@link CompactFieldMap} replaces
 * {@code Collections.unmodifiableSequencedMap(new LinkedHashMap<>(fields))} behind
 * {@link Artifact#fields()} — measured at 462.5 B per map against the compact shape's 126.7 B, over
 * 5,594,868 non-empty maps on {@code liferay-portal}.
 *
 * <p>It is a representation swap under a published contract, so every case here asserts that some
 * observable property is <em>unchanged</em>. The cases are chosen so that each one fails for a
 * distinct reason: a plausible implementation that gets any single requirement wrong reddens exactly
 * one of them.
 */
class CompactFieldMapTest {

    private static Map<String, Object> source() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("zeta", "z1");
        m.put("alpha", "a1");
        m.put("mu", 3);
        return m;
    }

    private static Artifact artifact(Map<String, Object> fields) {
        Evidence evidence = new Evidence("test", "src/F.java", 1, 1, "F", "fixture", Confidence.EXACT);
        return new Artifact("java.class:F", "java.class", "root", "F", "F", "summary", "java.class:F",
                "src/F.java", fields, "java-source", "artifacts-1", List.of(evidence));
    }

    // ---------------------------------------------------------------- FR-001: encounter order

    @Test
    void iteratesInSourceEncounterOrder() {
        CompactFieldMap map = CompactFieldMap.copyOf(source());
        assertThat(map.keySet()).containsExactly("zeta", "alpha", "mu");
        assertThat(map.values()).containsExactly("z1", "a1", 3);
        assertThat(map.entrySet()).extracting(Map.Entry::getKey).containsExactly("zeta", "alpha", "mu");
    }

    /**
     * "Encounter order", not "insertion order": today's {@code new LinkedHashMap<>(fields)} copies
     * whatever order the source's own iterator yields, and for a {@link TreeMap} that is key order.
     * A representation that special-cased {@code LinkedHashMap} would silently change these.
     */
    @Test
    void aTreeMapSourceKeepsItsOwnEncounterOrder() {
        Map<String, Object> tree = new TreeMap<>(source());
        assertThat(CompactFieldMap.copyOf(tree).keySet()).containsExactly("alpha", "mu", "zeta");
    }

    @Test
    void aReversedViewSourceKeepsItsOwnEncounterOrder() {
        SequencedMap<String, Object> reversed = new LinkedHashMap<>(source()).reversed();
        assertThat(CompactFieldMap.copyOf(reversed).keySet()).containsExactly("mu", "alpha", "zeta");
    }

    // ---------------------------------------------------------------- FR-002: is a SequencedMap

    @Test
    void isASequencedMap() {
        assertThat(CompactFieldMap.copyOf(source())).isInstanceOf(SequencedMap.class);
    }

    // ---------------------------------------------------------------- FR-004: Map equality contract

    @Test
    void equalsAndHashCodeMatchAnyMapWithTheSameMappings() {
        CompactFieldMap map = CompactFieldMap.copyOf(source());
        Map<String, Object> hash = new HashMap<>(source());
        Map<String, Object> immutable = Map.copyOf(source());
        assertThat(map).isEqualTo(hash).isEqualTo(immutable);
        assertThat(hash).isEqualTo(map);
        assertThat(immutable).isEqualTo(map);
        assertThat(map.hashCode()).isEqualTo(hash.hashCode()).isEqualTo(immutable.hashCode());
    }

    /**
     * Ordering is a property of iteration and must never leak into equality: two field maps holding
     * the same mappings in different encounter orders are equal. An {@code equals} that compared the
     * arrays positionally would pass every other case here and break {@link Artifact}'s record
     * equality against artifacts whose fields took the {@code Map.copyOf} branch.
     */
    @Test
    void equalityIgnoresEncounterOrder() {
        Map<String, Object> forward = new LinkedHashMap<>(source());
        SequencedMap<String, Object> backward = new LinkedHashMap<>(source()).reversed();
        CompactFieldMap a = CompactFieldMap.copyOf(forward);
        CompactFieldMap b = CompactFieldMap.copyOf(backward);
        assertThat(a.keySet()).containsExactly("zeta", "alpha", "mu");
        assertThat(b.keySet()).containsExactly("mu", "alpha", "zeta");
        assertThat(a).isEqualTo(b);
        assertThat(a.hashCode()).isEqualTo(b.hashCode());
    }

    @Test
    void isNotEqualToAMapWithDifferentMappings() {
        CompactFieldMap map = CompactFieldMap.copyOf(source());
        Map<String, Object> different = new LinkedHashMap<>(source());
        different.put("alpha", "changed");
        assertThat(map).isNotEqualTo(different);
        assertThat(map).isNotEqualTo(Map.of("zeta", "z1", "alpha", "a1"));
    }

    // ---------------------------------------------------------------- FR-012: Object-keyed queries

    @Test
    void objectKeyedQueriesAcceptAnyTypeWithoutThrowing() {
        CompactFieldMap map = CompactFieldMap.copyOf(source());
        assertThat(map.get(42)).isNull();
        assertThat(map.containsKey(42)).isFalse();
        assertThat(map.containsValue(new Object())).isFalse();
    }

    /**
     * A scan written {@code keys[i].equals(key)} passes every non-String case above and NPEs here.
     * {@code Objects.equals} is the only correct shape.
     */
    @Test
    void nullArgumentsAreAnsweredNotThrown() {
        CompactFieldMap map = CompactFieldMap.copyOf(source());
        assertThat(map.get(null)).isNull();
        assertThat(map.containsKey(null)).isFalse();
        assertThat(map.containsValue(null)).isFalse();
    }

    @Test
    void lookupsAreExact() {
        CompactFieldMap map = CompactFieldMap.copyOf(source());
        assertThat(map.get("zeta")).isEqualTo("z1");
        assertThat(map.get("mu")).isEqualTo(3);
        assertThat(map.get("absent")).isNull();
        assertThat(map.containsKey("alpha")).isTrue();
        assertThat(map.containsValue("a1")).isTrue();
        assertThat(map.size()).isEqualTo(3);
        assertThat(map.isEmpty()).isFalse();
    }

    /**
     * {@code entrySet().contains} must compare the VALUE too. An implementation that resolved the key
     * and stopped passes every other case here — the present-entry and absent-key cases both agree
     * with a key-only check — so this is the one that makes {@code containsEntry} mean what it says.
     */
    @Test
    void entrySetContainsComparesTheValueNotOnlyTheKey() {
        CompactFieldMap map = CompactFieldMap.copyOf(source());
        assertThat(map.entrySet().contains(Map.entry("zeta", "z1"))).isTrue();
        assertThat(map.entrySet().contains(Map.entry("zeta", "WRONG"))).isFalse();
        assertThat(map.entrySet().contains(Map.entry("absent", "z1"))).isFalse();
        assertThat(map.entrySet().contains("not an entry")).isFalse();
    }

    // ---------------------------------------------------------------- FR-013: SequencedMap ops

    @Test
    void firstAndLastEntryFollowEncounterOrder() {
        CompactFieldMap map = CompactFieldMap.copyOf(source());
        assertThat(map.firstEntry()).isEqualTo(Map.entry("zeta", "z1"));
        assertThat(map.lastEntry()).isEqualTo(Map.entry("mu", 3));
    }

    @Test
    void reversedIteratesTheReverseOfEncounterOrder() {
        CompactFieldMap map = CompactFieldMap.copyOf(source());
        assertThat(map.reversed().keySet()).containsExactly("mu", "alpha", "zeta");
        assertThat(map.reversed().values()).containsExactly(3, "a1", "z1");
        assertThat(map.reversed().firstEntry()).isEqualTo(Map.entry("mu", 3));
        assertThat(map.reversed().lastEntry()).isEqualTo(Map.entry("zeta", "z1"));
    }

    /**
     * {@code reversed()} must not itself be a {@code CompactFieldMap}, or {@link Artifact}'s
     * identity fast-path would adopt the view instead of copying it into its own encounter order.
     */
    @Test
    void reversedIsNotItselfACompactFieldMap() {
        assertThat(CompactFieldMap.copyOf(source()).reversed()).isNotInstanceOf(CompactFieldMap.class);
    }

    // ---------------------------------------------------------------- FR-003: immutability

    @Test
    void everyMutatorThrows() {
        CompactFieldMap map = CompactFieldMap.copyOf(source());
        assertThatThrownBy(() -> map.put("k", "v")).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> map.remove("zeta")).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> map.putAll(Map.of("k", "v"))).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(map::clear).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> map.putFirst("k", "v")).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> map.putLast("k", "v")).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(map::pollFirstEntry).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(map::pollLastEntry).isInstanceOf(UnsupportedOperationException.class);
    }

    /**
     * {@code AbstractMap} inherits these from {@code Map} and they silently SUCCEED on a no-op —
     * {@code computeIfAbsent} for a present key just returns the value without calling {@code put}.
     * Today's {@code Collections.unmodifiable…} wrapper throws unconditionally, so inheriting the
     * defaults would be a real regression in immutability, not a nicety.
     */
    @Test
    void defaultMutatorsThrowEvenWhenTheCallWouldBeANoOp() {
        CompactFieldMap map = CompactFieldMap.copyOf(source());
        assertThatThrownBy(() -> map.computeIfAbsent("zeta", k -> "other"))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> map.computeIfPresent("absent", (k, v) -> "other"))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> map.compute("zeta", (k, v) -> v))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> map.merge("zeta", "other", (a, b) -> a))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> map.replace("absent", "other"))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> map.replace("zeta", "nope", "other"))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> map.replaceAll((k, v) -> v))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> map.putIfAbsent("zeta", "other"))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> map.remove("absent", "value"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    /**
     * FR-003 says <em>every</em> mutating method on <em>each</em> view throws. That is not a
     * formality: {@code AbstractCollection.remove}, {@code removeAll} and {@code retainAll} are
     * implemented over {@code iterator().remove()}, so they only throw when they happen to find a
     * matching element — {@code keySet().remove("absent")} would quietly return {@code false} and a
     * caller could believe the map is mutable-but-empty-handed. Each is overridden, and each is
     * asserted here for both a present and an absent argument.
     */
    @Test
    void everyViewRejectsEveryMutation() {
        CompactFieldMap map = CompactFieldMap.copyOf(source());

        assertViewIsImmutable(map.keySet(), "zeta", "absent");
        assertViewIsImmutable(map.values(), "z1", "absent");
        assertViewIsImmutable(map.entrySet(), Map.entry("zeta", "z1"), Map.entry("absent", "x"));

        assertThatThrownBy(() -> map.entrySet().iterator().next().setValue("other"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void assertViewIsImmutable(Collection<?> view, Object present, Object absent) {
        Collection raw = view;
        assertThat(raw.contains(present)).isTrue();
        assertThat(raw.contains(absent)).isFalse();
        assertThatThrownBy(() -> raw.add(present)).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> raw.addAll(List.of(present))).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> raw.remove(present)).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> raw.remove(absent)).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> raw.removeAll(List.of(present))).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> raw.removeAll(List.of(absent))).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> raw.retainAll(List.of(present))).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> raw.retainAll(List.of())).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> raw.removeIf(x -> false)).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(raw::clear).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void theReversedViewIsImmutableToo() {
        SequencedMap<String, Object> reversed = CompactFieldMap.copyOf(source()).reversed();
        assertThatThrownBy(() -> reversed.put("k", "v")).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> reversed.keySet().remove("zeta")).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> reversed.values().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> reversed.entrySet().clear()).isInstanceOf(UnsupportedOperationException.class);
    }

    /**
     * The iterators are hand-written, so their exhausted state is behaviour this feature owns rather
     * than behaviour it inherits.
     */
    @Test
    void exhaustedViewIteratorsThrowNoSuchElement() {
        CompactFieldMap map = CompactFieldMap.copyOf(new LinkedHashMap<>(Map.of("only", "value")));
        Iterator<String> keys = map.keySet().iterator();
        Iterator<Object> values = map.values().iterator();
        Iterator<Map.Entry<String, Object>> entries = map.entrySet().iterator();
        keys.next();
        values.next();
        entries.next();
        assertThat(keys.hasNext()).isFalse();
        assertThatThrownBy(keys::next).isInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(values::next).isInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(entries::next).isInstanceOf(NoSuchElementException.class);
    }

    /**
     * FR-013 says every mutating method on the views throws, and {@code SequencedMap} adds three view
     * accessors with their own mutators on top of the plain {@code Map} ones. They do throw — they
     * route through {@code pollFirstEntry} and the overridden {@code keySet()} — but "it happens to
     * work through a delegate" is exactly the kind of thing a later refactor breaks silently.
     */
    @Test
    void theSequencedViewMutatorsThrowToo() {
        CompactFieldMap map = CompactFieldMap.copyOf(source());
        assertThatThrownBy(() -> map.sequencedKeySet().removeFirst())
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> map.sequencedKeySet().removeLast())
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> map.sequencedValues().removeFirst())
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> map.sequencedEntrySet().removeFirst())
                .isInstanceOf(UnsupportedOperationException.class);
        assertThat(map.sequencedKeySet()).containsExactly("zeta", "alpha", "mu");
        assertThat(map.sequencedEntrySet().getFirst()).isEqualTo(Map.entry("zeta", "z1"));
    }

    // ---------------------------------------------------------------- FR-005: null rejection

    @Test
    void aNullValueIsRejectedNamingTheOffendingKey() {
        Map<String, Object> withNullValue = new LinkedHashMap<>();
        withNullValue.put("owner", null);
        assertThatThrownBy(() -> CompactFieldMap.copyOf(withNullValue))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("artifact field has a null key or value: owner");
    }

    @Test
    void aNullKeyIsRejected() {
        Map<String, Object> withNullKey = new LinkedHashMap<>();
        withNullKey.put(null, "value");
        assertThatThrownBy(() -> CompactFieldMap.copyOf(withNullKey))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("artifact field has a null key or value: null");
    }

    /**
     * The arrays are sized from {@code size()} before the entry walk, so a source whose {@code size()}
     * disagrees with its own iterator would overflow or leave trailing {@code null} keys in a live map
     * — where {@code new LinkedHashMap<>(fields)} simply grew. The realistic route there is a map
     * another thread is writing while an extractor hands it over. Both directions fail closed.
     */
    @Test
    void aSourceWhoseSizeUnderReportsIsRefusedRatherThanTruncated() {
        assertThatThrownBy(() -> CompactFieldMap.copyOf(new LyingSizeMap(source(), 2)))
                .isInstanceOf(ConcurrentModificationException.class)
                .hasMessage("field map yielded more entries than its reported size of 2");
    }

    @Test
    void aSourceWhoseSizeOverReportsIsRefusedRatherThanPaddedWithNulls() {
        assertThatThrownBy(() -> CompactFieldMap.copyOf(new LyingSizeMap(source(), 5)))
                .isInstanceOf(ConcurrentModificationException.class)
                .hasMessage("field map yielded 3 entries but reported size 5");
    }

    /**
     * Feature 463: {@code Artifact} sorts an order-less map into a fresh copy before it reaches
     * {@code copyOf}, which would hide the caller's map from the guard above. The guard must still
     * fire for a map handed to the constructor, in both directions. Claimed sizes 2 and 5 send the
     * order-less map down the sorted path, where Artifact's own check fires (its message is pinned);
     * at claimed size 1 it is passed through and CompactFieldMap's guard fires. The sequenced map
     * covers the unchanged pass-through and the lazily copied paths.
     */
    @Test
    void anArtifactBuiltFromAMapWhoseSizeLiesIsRefusedOnEveryPath() {
        for (int claimed : new int[] {1, 2, 5}) {
            var orderLess = assertThatThrownBy(() -> artifact(new LyingSizeMap(source(), claimed)))
                    .as("order-less, claimed size %d", claimed)
                    .isInstanceOf(ConcurrentModificationException.class);
            if (claimed > 1) {
                orderLess.hasMessage("field map yielded 3 entries but reported size " + claimed);
            }
            assertThatThrownBy(() -> artifact(new LyingSizeSequencedMap(source(), claimed)))
                    .as("sequenced and unchanged, claimed size %d", claimed)
                    .isInstanceOf(ConcurrentModificationException.class);
            LinkedHashMap<String, Object> withNested = new LinkedHashMap<>(source());
            withNested.put("nested", Map.of("b", "2", "a", "1"));
            assertThat(withNested).hasSize(4);
            assertThatThrownBy(() -> artifact(new LyingSizeSequencedMap(withNested, claimed)))
                    .as("sequenced with a value that is copied, claimed size %d", claimed)
                    .isInstanceOf(ConcurrentModificationException.class)
                    .hasMessage("field map yielded 4 entries but reported size " + claimed);
        }
    }

    /** The sequenced variant: {@code Artifact} keeps its encounter order and so takes the other path. */
    private static final class LyingSizeSequencedMap extends LinkedHashMap<String, Object> {
        private final int claimedSize;

        private LyingSizeSequencedMap(Map<String, Object> delegate, int claimedSize) {
            super(delegate);
            this.claimedSize = claimedSize;
        }

        @Override
        public int size() {
            return claimedSize;
        }
    }

    /** A map whose {@code size()} disagrees with its {@code entrySet()} — the shape above, minimally. */
    private static final class LyingSizeMap extends java.util.AbstractMap<String, Object> {
        private final Map<String, Object> delegate;
        private final int claimedSize;

        private LyingSizeMap(Map<String, Object> delegate, int claimedSize) {
            this.delegate = delegate;
            this.claimedSize = claimedSize;
        }

        @Override
        public java.util.Set<Map.Entry<String, Object>> entrySet() {
            return delegate.entrySet();
        }

        @Override
        public int size() {
            return claimedSize;
        }
    }

    // ---------------------------------------------------------------- edge: size 1

    @Test
    void aSingleEntryMapIsCorrectAtBothEnds() {
        CompactFieldMap map = CompactFieldMap.copyOf(new LinkedHashMap<>(Map.of("only", "value")));
        assertThat(map.size()).isEqualTo(1);
        assertThat(map.get("only")).isEqualTo("value");
        assertThat(map.containsKey("only")).isTrue();
        assertThat(map.firstEntry()).isEqualTo(map.lastEntry()).isEqualTo(Map.entry("only", "value"));
        assertThat(map.keySet()).containsExactly("only");
        assertThat(map.reversed().keySet()).containsExactly("only");
    }

    // ---------------------------------------------------------------- FR-006/007/008/014: branches

    @Test
    void sequencedFieldsBecomeTheCompactRepresentation() {
        assertThat(artifact(source()).fields()).isInstanceOf(CompactFieldMap.class);
    }

    @Test
    void emptyFieldsStayTheSharedEmptyMap() {
        assertThat(artifact(Map.of()).fields()).isSameAs(Map.of());
    }

    /**
     * FR-014's concern, as feature 463 discharged it: a {@code HashMap}'s fields DO become a
     * {@code SequencedMap} now, but in key-sorted order, so {@code SearchableText.orderedValues}
     * emits exactly the bytes it emitted when it key-sorted them at flatten (feature 205), and the
     * fact cache writes and reloads that order instead of a hash-salted one (ROADMAP #216).
     */
    @Test
    void nonSequencedFieldsBecomeACompactMapInKeySortedOrder() {
        Map<String, Object> fields = artifact(new HashMap<>(source())).fields();
        assertThat(fields).isInstanceOf(CompactFieldMap.class);
        assertThat(java.util.List.copyOf(fields.keySet())).isSorted();
        assertThat(fields).isEqualTo(source());
    }

    @Test
    void reCopyingAnAlreadyCompactMapReturnsTheSameInstance() {
        Artifact a = artifact(source());
        Artifact b = artifact(a.fields());
        assertThat(b.fields()).isSameAs(a.fields());
    }

    @Test
    void aForeignSequencedMapIsStillCopied() {
        Map<String, Object> mutable = new LinkedHashMap<>(source());
        Artifact a = artifact(mutable);
        assertThat(a.fields()).isNotSameAs(mutable);
        mutable.put("added", "later");
        assertThat(a.fields()).doesNotContainKey("added");
        assertThat(a.fields().keySet()).containsExactly("zeta", "alpha", "mu");
    }

    /**
     * The identity fast-path keys off the concrete compact type, so a view derived from one is a
     * foreign map and must be copied — in its own encounter order, not the original's.
     */
    @Test
    void aReversedViewOfAnArtifactsFieldsIsCopiedNotAdopted() {
        Artifact a = artifact(source());
        Artifact b = artifact(((SequencedMap<String, Object>) a.fields()).reversed());
        assertThat(b.fields()).isNotSameAs(a.fields());
        assertThat(b.fields().keySet()).containsExactly("mu", "alpha", "zeta");
    }

    // ---------------------------------------------------------------- trap 2 and record equality

    /**
     * Trap 2. {@link SearchableText#orderedValues} branches on {@code instanceof SequencedMap} too,
     * so a nested value that is a {@code CompactFieldMap} must keep encounter order rather than be
     * key-sorted. The nested map must be an artifact's own {@code fields()} nested inside a SECOND
     * artifact, so the outer copy runs over it — flattening the caller's raw LinkedHashMap would
     * green even if the copy re-wrapped its nested values.
     *
     * <p>Not expected to be red before the wiring: an {@code UnmodifiableSequencedMap} is already a
     * {@code SequencedMap}. This pins the property after the representation changes.
     */
    @Test
    void aNestedCompactMapKeepsEncounterOrderWhenFlattened() {
        Map<String, Object> innerFields = new LinkedHashMap<>();
        innerFields.put("zeta", "z1");
        innerFields.put("alpha", "a1");
        innerFields.put("mu", "m1");
        Artifact inner = artifact(innerFields);

        Map<String, Object> outerFields = new LinkedHashMap<>();
        outerFields.put("nested", inner.fields());
        Artifact outer = artifact(outerFields);

        assertThat(SearchableText.indexed(outer))
                .isEqualTo("java.class:F java.class F F z1 a1 m1")
                .doesNotContain("a1 m1 z1");
    }

    /**
     * Record equality must not start depending on which {@code Map} class an extractor happened to
     * use — the exact failure mode feature 347 found in the null check.
     */
    @Test
    void artifactsWithTheSameFieldsAreEqualAcrossBothBranches() {
        Artifact sequenced = artifact(source());
        Artifact hashed = artifact(new HashMap<>(source()));
        assertThat(sequenced).isEqualTo(hashed);
        assertThat(sequenced.hashCode()).isEqualTo(hashed.hashCode());
    }
}
