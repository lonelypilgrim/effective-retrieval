package io.effective.retrieval.javaparse;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.ListIterator;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

/**
 * Feature 486 (FR-004, research R2): the one empty list shared by every compacted node.
 *
 * <p>JavaParser declares a node's child, orphan-comment and observer lists as {@code ArrayList}
 * fields, so the shared value must be an {@code ArrayList}. Most nodes leave at least one of the
 * three empty, and each empty {@code ArrayList} costs 24 bytes of retained heap. {@link AstCompaction}
 * points those fields here.
 *
 * <p>Because one instance is read from every extractor thread, nothing may write it:
 * <ul>
 *   <li>growth throws {@link CompactedTreeException};
 *   <li>index access throws {@link IndexOutOfBoundsException}, and first/last access
 *       {@link NoSuchElementException}, exactly as on an empty {@code ArrayList};
 *   <li>every operation that cannot change an empty list returns without calling {@code super}, so
 *       {@code modCount} is never written;
 *   <li>the inherited reads never write.
 * </ul>
 */
final class CompactedEmptyList<E> extends ArrayList<E> {

    private static final long serialVersionUID = 1L;

    @SuppressWarnings("rawtypes")
    static final CompactedEmptyList INSTANCE = new CompactedEmptyList<>();

    private static final Object[] EMPTY_ARRAY = new Object[0];

    @SuppressWarnings("rawtypes")
    private static final ListIterator EMPTY_ITERATOR = new EmptyIterator();

    private CompactedEmptyList() {
        super(0);
    }

    /** For tests only: proves the no-ops never wrote the shared {@code modCount}. */
    /** A deserialized copy resolves to the shared instance, so no second empty list appears. */
    @java.io.Serial
    private Object readResolve() {
        return INSTANCE;
    }

    int modCountForTest() {
        return modCount;
    }

    // Growth: refused.

    @Override
    public boolean add(E element) {
        throw new CompactedTreeException("add");
    }

    @Override
    public void add(int index, E element) {
        checkInsertIndex(index);
        throw new CompactedTreeException("add(int)");
    }

    @Override
    public boolean addAll(Collection<? extends E> elements) {
        if (elements.isEmpty()) {
            return false;
        }
        throw new CompactedTreeException("addAll");
    }

    @Override
    public boolean addAll(int index, Collection<? extends E> elements) {
        checkInsertIndex(index);
        if (elements.isEmpty()) {
            return false;
        }
        throw new CompactedTreeException("addAll(int)");
    }

    @Override
    public void addFirst(E element) {
        throw new CompactedTreeException("addFirst");
    }

    @Override
    public void addLast(E element) {
        throw new CompactedTreeException("addLast");
    }

    // Index and first/last access: the empty list's failures.

    @Override
    public E get(int index) {
        throw outOfBounds(index);
    }

    @Override
    public E set(int index, E element) {
        throw outOfBounds(index);
    }

    @Override
    public E remove(int index) {
        throw outOfBounds(index);
    }

    @Override
    public E getFirst() {
        throw new NoSuchElementException();
    }

    @Override
    public E getLast() {
        throw new NoSuchElementException();
    }

    @Override
    public E removeFirst() {
        throw new NoSuchElementException();
    }

    @Override
    public E removeLast() {
        throw new NoSuchElementException();
    }

    // No-ops: an empty list cannot change, and super would write modCount.

    @Override
    public boolean remove(Object element) {
        return false;
    }

    @Override
    public boolean removeIf(Predicate<? super E> filter) {
        Objects.requireNonNull(filter);
        return false;
    }

    @Override
    public boolean removeAll(Collection<?> elements) {
        Objects.requireNonNull(elements);
        return false;
    }

    @Override
    public boolean retainAll(Collection<?> elements) {
        Objects.requireNonNull(elements);
        return false;
    }

    @Override
    public void clear() {
    }

    @Override
    public void trimToSize() {
    }

    @Override
    public void ensureCapacity(int minCapacity) {
    }

    @Override
    public void sort(Comparator<? super E> comparator) {
    }

    @Override
    public void replaceAll(UnaryOperator<E> operator) {
        Objects.requireNonNull(operator);
    }

    @Override
    protected void removeRange(int fromIndex, int toIndex) {
        if (fromIndex != 0 || toIndex != 0) {
            throw new IndexOutOfBoundsException("fromIndex " + fromIndex + ", toIndex " + toIndex + ", size 0");
        }
    }

    // Views and copies.

    @Override
    @SuppressWarnings("unchecked")
    public Iterator<E> iterator() {
        return EMPTY_ITERATOR;
    }

    @Override
    @SuppressWarnings("unchecked")
    public ListIterator<E> listIterator() {
        return EMPTY_ITERATOR;
    }

    @Override
    @SuppressWarnings("unchecked")
    public ListIterator<E> listIterator(int index) {
        if (index != 0) {
            throw outOfBounds(index);
        }
        return EMPTY_ITERATOR;
    }

    @Override
    public List<E> subList(int fromIndex, int toIndex) {
        // The JDK's order of checks: negative from, then to beyond size, then from > to (IAE).
        if (fromIndex < 0) {
            throw new IndexOutOfBoundsException("fromIndex = " + fromIndex);
        }
        if (toIndex > 0) {
            throw new IndexOutOfBoundsException("toIndex = " + toIndex);
        }
        if (fromIndex > toIndex) {
            throw new IllegalArgumentException("fromIndex(" + fromIndex + ") > toIndex(" + toIndex + ")");
        }
        return this;
    }

    @Override
    public List<E> reversed() {
        return this;
    }

    @Override
    public Object[] toArray() {
        return EMPTY_ARRAY;
    }

    /** A plain, mutable, independent empty list: the copy belongs to its caller. */
    @Override
    public Object clone() {
        return new ArrayList<E>();
    }

    private static void checkInsertIndex(int index) {
        if (index != 0) {
            throw outOfBounds(index);
        }
    }

    private static IndexOutOfBoundsException outOfBounds(int index) {
        return new IndexOutOfBoundsException("Index " + index + " out of bounds for length 0");
    }

    /** The shared iterator: no element, no cursor state, so it is safe to share. */
    private static final class EmptyIterator implements ListIterator<Object> {

        @Override
        public boolean hasNext() {
            return false;
        }

        @Override
        public Object next() {
            throw new NoSuchElementException();
        }

        @Override
        public boolean hasPrevious() {
            return false;
        }

        @Override
        public Object previous() {
            throw new NoSuchElementException();
        }

        @Override
        public int nextIndex() {
            return 0;
        }

        @Override
        public int previousIndex() {
            return -1;
        }

        @Override
        public void remove() {
            throw new IllegalStateException();
        }

        @Override
        public void set(Object element) {
            throw new IllegalStateException();
        }

        @Override
        public void add(Object element) {
            throw new CompactedTreeException("listIterator.add");
        }

        @Override
        public void forEachRemaining(Consumer<? super Object> action) {
            Objects.requireNonNull(action);
        }
    }
}
