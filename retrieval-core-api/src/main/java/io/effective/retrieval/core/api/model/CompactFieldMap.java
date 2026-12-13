package io.effective.retrieval.core.api.model;

import java.util.AbstractCollection;
import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.Collection;
import java.util.Collections;
import java.util.ConcurrentModificationException;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.SequencedMap;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.function.Predicate;

/**
 * An immutable, encounter-order-preserving map of an {@link Artifact}'s fields, stored as two
 * parallel arrays rather than a linked hash table.
 *
 * <p><b>Why this exists.</b> At the {@code -Xmx8g} persist-phase peak on {@code liferay-portal},
 * {@code Collections.unmodifiableSequencedMap(new LinkedHashMap<>(fields))} accounted for
 * 2,693,417,560 bytes — 33.2% of a 7.55 GiB live set — across 5,667,978 maps averaging 7.03 entries.
 * The ordering requirement behind that shape is real (feature 205's byte-stable {@code
 * searchableText} flatten dies under {@code Map.copyOf}'s hash-salted {@code MapN}); a linked hash
 * table is simply the most expensive way to satisfy it. Measured per map: 462.5 B for the wrapper,
 * 126.7 B for this shape.
 *
 * <p><b>Encounter order, not insertion order.</b> {@code copyOf} preserves whatever order the source
 * map's own iterator yields — which is what {@code new LinkedHashMap<>(fields)} copied, and which is
 * key order for a {@code TreeMap} and reverse order for a {@code reversed()} view.
 *
 * <p><b>Ordering lives in iteration, never in equality.</b> {@code equals} and {@code hashCode} are
 * inherited from {@link AbstractMap} and therefore obey {@link Map}'s contract: equal to any map with
 * the same mappings, whatever its type or iteration order. Overriding them positionally would break
 * {@link Artifact}'s record equality against artifacts whose fields took the {@code Map.copyOf}
 * branch.
 *
 * <p><b>Package-private, and with no array-taking factory.</b> {@link Artifact#copyFields} returns an
 * existing instance unchanged rather than re-copying it, which is only safe because no caller can
 * construct one over arrays it still holds. This is not a general-purpose collection and plugins must
 * not be able to name it.
 *
 * <p>Lookup is a linear scan. At a measured mean of 7.03 keys that is competitive with hashing and
 * allocates nothing.
 */
final class CompactFieldMap extends AbstractMap<String, Object> implements SequencedMap<String, Object> {

    private final String[] keys;
    private final Object[] values;

    private CompactFieldMap(String[] keys, Object[] values) {
        this.keys = keys;
        this.values = values;
    }

    /**
     * Copies {@code source} in its own encounter order, rejecting a null key or value by naming the
     * offending key.
     *
     * <p>The null check is not defensive tidiness. {@code Map.copyOf} rejects nulls and a plain
     * {@code LinkedHashMap} copy does not, so before feature 347 re-established it the same field
     * content was legal or illegal depending on which {@code Map} implementation an extractor
     * happened to pass — and a {@code fields.put(k, optional.orElse(null))} that used to fail loudly
     * at construction would have carried a null all the way into the snapshot.
     */
    static CompactFieldMap copyOf(Map<String, Object> source) {
        int size = source.size();
        String[] keys = new String[size];
        Object[] values = new Object[size];
        int i = 0;
        for (Map.Entry<String, Object> entry : source.entrySet()) {
            // The arrays are sized from size() before the walk, so a source whose size() disagrees
            // with its own iterator would either overflow or leave trailing null keys inside a live
            // map — a silent corruption where `new LinkedHashMap<>(fields)` simply grew. The obvious
            // way to get there is a map another thread is writing while an extractor hands it over.
            // Fail closed at both ends rather than publish a half-filled map.
            if (i == size) {
                throw new ConcurrentModificationException(
                        "field map yielded more entries than its reported size of " + size);
            }
            String key = entry.getKey();
            Object value = entry.getValue();
            if (key == null || value == null) {
                throw new NullPointerException("artifact field has a null key or value: " + key);
            }
            keys[i] = key;
            values[i] = value;
            i++;
        }
        if (i != size) {
            throw new ConcurrentModificationException(
                    "field map yielded " + i + " entries but reported size " + size);
        }
        return new CompactFieldMap(keys, values);
    }

    private int indexOf(Object key) {
        for (int i = 0; i < keys.length; i++) {
            if (Objects.equals(keys[i], key)) {
                return i;
            }
        }
        return -1;
    }

    // --- reads -----------------------------------------------------------------------------------

    /** Overridden so a size query does not walk {@code entrySet()} allocating an entry per element. */
    @Override
    public int size() {
        return keys.length;
    }

    @Override
    public boolean isEmpty() {
        return keys.length == 0;
    }

    @Override
    public Object get(Object key) {
        int index = indexOf(key);
        return index < 0 ? null : values[index];
    }

    @Override
    public boolean containsKey(Object key) {
        return indexOf(key) >= 0;
    }

    @Override
    public boolean containsValue(Object value) {
        for (Object candidate : values) {
            if (Objects.equals(candidate, value)) {
                return true;
            }
        }
        return false;
    }

    // --- views -----------------------------------------------------------------------------------

    @Override
    public Set<Map.Entry<String, Object>> entrySet() {
        return new IndexedSet<>(i -> Map.entry(keys[i], values[i]), this::containsEntry);
    }

    @Override
    public Set<String> keySet() {
        return new IndexedSet<>(i -> keys[i], this::containsKey);
    }

    private boolean containsEntry(Object candidate) {
        if (!(candidate instanceof Map.Entry<?, ?> entry)) {
            return false;
        }
        int index = indexOf(entry.getKey());
        return index >= 0 && Objects.equals(values[index], entry.getValue());
    }

    @Override
    public Collection<Object> values() {
        return new ImmutableValues();
    }

    // --- SequencedMap ----------------------------------------------------------------------------

    @Override
    public Map.Entry<String, Object> firstEntry() {
        return keys.length == 0 ? null : Map.entry(keys[0], values[0]);
    }

    @Override
    public Map.Entry<String, Object> lastEntry() {
        int last = keys.length - 1;
        return last < 0 ? null : Map.entry(keys[last], values[last]);
    }

    /**
     * A reversed, immutable view. It is deliberately <b>not</b> a {@code CompactFieldMap}: a view
     * that reported the concrete type would be adopted by {@link Artifact#copyFields}'s identity
     * fast-path and the artifact would silently take the unreversed instance.
     *
     * <p>Materializes a copy rather than wrapping lazily. For an immutable map a snapshot and a view
     * are observationally identical, and this is not a hot path — nothing in the indexing pipeline
     * reverses a field map.
     */
    @Override
    public SequencedMap<String, Object> reversed() {
        LinkedHashMap<String, Object> reversed = new LinkedHashMap<>(keys.length * 2);
        for (int i = keys.length - 1; i >= 0; i--) {
            reversed.put(keys[i], values[i]);
        }
        return Collections.unmodifiableSequencedMap(reversed);
    }

    // --- mutation: every path throws -------------------------------------------------------------
    //
    // AbstractMap supplies put/remove/... as throwing or as no-op-tolerant defaults, and Map supplies
    // computeIfAbsent and friends as defaults that SUCCEED when the call happens to be a no-op —
    // computeIfAbsent for a present key just returns the value without ever calling put. The wrapper
    // this class replaces threw unconditionally, so inheriting those defaults would be a real loss of
    // immutability rather than a nicety. Every one is overridden.

    @Override
    public Object put(String key, Object value) {
        throw new UnsupportedOperationException();
    }

    @Override
    public Object remove(Object key) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void putAll(Map<? extends String, ?> map) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void clear() {
        throw new UnsupportedOperationException();
    }

    @Override
    public Object putIfAbsent(String key, Object value) {
        throw new UnsupportedOperationException();
    }

    @Override
    public boolean remove(Object key, Object value) {
        throw new UnsupportedOperationException();
    }

    @Override
    public boolean replace(String key, Object oldValue, Object newValue) {
        throw new UnsupportedOperationException();
    }

    @Override
    public Object replace(String key, Object value) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void replaceAll(BiFunction<? super String, ? super Object, ?> function) {
        throw new UnsupportedOperationException();
    }

    @Override
    public Object computeIfAbsent(String key, Function<? super String, ?> mappingFunction) {
        throw new UnsupportedOperationException();
    }

    @Override
    public Object computeIfPresent(String key, BiFunction<? super String, ? super Object, ?> function) {
        throw new UnsupportedOperationException();
    }

    @Override
    public Object compute(String key, BiFunction<? super String, ? super Object, ?> function) {
        throw new UnsupportedOperationException();
    }

    @Override
    public Object merge(String key, Object value, BiFunction<? super Object, ? super Object, ?> function) {
        throw new UnsupportedOperationException();
    }

    @Override
    public Object putFirst(String key, Object value) {
        throw new UnsupportedOperationException();
    }

    @Override
    public Object putLast(String key, Object value) {
        throw new UnsupportedOperationException();
    }

    @Override
    public Map.Entry<String, Object> pollFirstEntry() {
        throw new UnsupportedOperationException();
    }

    @Override
    public Map.Entry<String, Object> pollLastEntry() {
        throw new UnsupportedOperationException();
    }

    // --- view implementations --------------------------------------------------------------------

    /**
     * One index-addressed immutable view serves both {@code keySet()} and {@code entrySet()}; they
     * differ only in what index {@code i} means. The mutators cannot be factored into a shared
     * interface with default methods, because {@code AbstractCollection}'s concrete {@code add} /
     * {@code remove} / {@code clear} would win over any default — so they are declared once here
     * rather than three times.
     *
     * <p>They are declared at all because {@code AbstractCollection} implements {@code remove},
     * {@code removeAll} and {@code retainAll} over {@code iterator().remove()}: those throw only when
     * a matching element happens to be found, so {@code keySet().remove("absent")} would quietly
     * return {@code false} on a map that is supposed to be immutable.
     */
    private final class IndexedSet<E> extends AbstractSet<E> {

        private final IntFunction<E> element;
        private final Predicate<Object> contains;

        private IndexedSet(IntFunction<E> element, Predicate<Object> contains) {
            this.element = element;
            this.contains = contains;
        }

        @Override
        public Iterator<E> iterator() {
            return new IndexedIterator<>(element);
        }

        @Override
        public int size() {
            return keys.length;
        }

        @Override
        public boolean contains(Object candidate) {
            return contains.test(candidate);
        }

        @Override
        public boolean add(E element) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean addAll(Collection<? extends E> elements) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean remove(Object element) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean removeAll(Collection<?> elements) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean retainAll(Collection<?> elements) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean removeIf(Predicate<? super E> filter) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void clear() {
            throw new UnsupportedOperationException();
        }
    }

    /**
     * {@code values()} cannot reuse {@link IndexedSet}: field values may repeat, and a {@code Set}
     * that iterates duplicates is a lie the {@code Map} contract does not permit.
     */
    private final class ImmutableValues extends AbstractCollection<Object> {

        @Override
        public Iterator<Object> iterator() {
            return new IndexedIterator<>(i -> values[i]);
        }

        @Override
        public int size() {
            return values.length;
        }

        @Override
        public boolean contains(Object value) {
            return containsValue(value);
        }

        @Override
        public boolean add(Object value) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean addAll(Collection<?> valuesToAdd) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean remove(Object value) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean removeAll(Collection<?> valuesToRemove) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean retainAll(Collection<?> valuesToKeep) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean removeIf(Predicate<? super Object> filter) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void clear() {
            throw new UnsupportedOperationException();
        }
    }

    /** Walks the parallel arrays in index order; {@code remove()} is left inherited and throwing. */
    private final class IndexedIterator<E> implements Iterator<E> {

        private final IntFunction<E> element;
        private int index;

        private IndexedIterator(IntFunction<E> element) {
            this.element = element;
        }

        @Override
        public boolean hasNext() {
            return index < keys.length;
        }

        @Override
        public E next() {
            if (index >= keys.length) {
                throw new NoSuchElementException();
            }
            return element.apply(index++);
        }
    }
}
