package io.effective.retrieval.javaparse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.ListIterator;
import java.util.NoSuchElementException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

/**
 * Feature 486 (TQ-006, FR-004): the shared empty list that replaces a node's empty child, orphan
 * comment and observer lists. One test per group of {@code data-model.md}'s behaviour table.
 *
 * <p>The list is shared by every compacted node of every cached tree, read from any extractor thread.
 * So no operation may write it: growth throws, and every operation that cannot change an empty list
 * returns without calling {@code super}, which would bump {@code modCount} (a data race on a shared
 * field). {@code modCount} is read through {@link CompactedEmptyList#modCountForTest()} because
 * {@code java.base} is not open to reflection.
 */
class CompactedEmptyListTest {

    @SuppressWarnings("unchecked")
    private static final CompactedEmptyList<String> LIST = CompactedEmptyList.INSTANCE;

    @Test
    void readsBehaveAsAnEmptyArrayList() {
        assertThat(LIST.size()).isZero();
        assertThat(LIST.isEmpty()).isTrue();
        assertThat(LIST.contains("x")).isFalse();
        assertThat(LIST.contains(null)).isFalse();
        assertThat(LIST.indexOf("x")).isEqualTo(-1);
        assertThat(LIST.lastIndexOf("x")).isEqualTo(-1);
        assertThat(LIST.containsAll(List.of())).isTrue();
        assertThat(LIST.containsAll(List.of("x"))).isFalse();
        assertThat(LIST.toArray(new String[0])).isEmpty();
        assertThat(LIST.equals(new ArrayList<>())).isTrue();
        assertThat(new ArrayList<>().equals(LIST)).isTrue();
        assertThat(LIST.equals(List.of("x"))).isFalse();
        assertThat(LIST.hashCode()).isEqualTo(1);
        assertThat(LIST.toString()).isEqualTo("[]");
        assertThat(LIST.stream().count()).isZero();
        assertThat(LIST.spliterator().estimateSize()).isZero();
        List<String> seen = new ArrayList<>();
        LIST.forEach(seen::add);
        assertThat(seen).isEmpty();
        assertThat(LIST.modCountForTest()).isZero();
    }

    /** Optional item taken from plan gate r1: {@code toArray()} never allocates. */
    @Test
    void toArrayReturnsOneSharedEmptyArray() {
        Object[] first = LIST.toArray();
        Object[] second = LIST.toArray();

        assertThat(first).isEmpty();
        assertThat(second).isSameAs(first);
    }

    @Test
    void indexOperationsFailWithIndexOutOfBounds() {
        assertIndexOutOfBounds(() -> LIST.get(0));
        assertIndexOutOfBounds(() -> LIST.set(0, "x"));
        assertIndexOutOfBounds(() -> LIST.remove(0));
        assertIndexOutOfBounds(() -> LIST.add(1, "x"));
        assertIndexOutOfBounds(() -> LIST.addAll(1, List.of("x")));
        assertIndexOutOfBounds(() -> LIST.addAll(1, List.of()));
        assertIndexOutOfBounds(() -> LIST.listIterator(1));
        assertIndexOutOfBounds(() -> LIST.subList(0, 1));
        assertIndexOutOfBounds(() -> LIST.subList(-1, 0));
        assertIndexOutOfBounds(() -> LIST.get(-1));
        assertIndexOutOfBounds(() -> LIST.add(-1, "x"));
        assertIndexOutOfBounds(() -> LIST.listIterator(-1));
        // Diff gate r1 (agy): from > to within bounds is the JDK's IllegalArgumentException.
        assertThatThrownBy(() -> LIST.subList(1, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ArrayList<String>().subList(1, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThat(LIST.modCountForTest()).isZero();
    }

    @Test
    void emptySequenceOperationsFailWithNoSuchElement() {
        assertThatThrownBy(LIST::getFirst).isExactlyInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(LIST::getLast).isExactlyInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(LIST::removeFirst).isExactlyInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(LIST::removeLast).isExactlyInstanceOf(NoSuchElementException.class);
        assertThat(LIST.modCountForTest()).isZero();
    }

    @Test
    void growthIsRefusedWithTheCompactedTreeException() {
        assertGrowthRefused(() -> LIST.add("x"), "add");
        assertGrowthRefused(() -> LIST.add(0, "x"), "add(int)");
        assertGrowthRefused(() -> LIST.addAll(List.of("x")), "addAll");
        assertGrowthRefused(() -> LIST.addAll(0, List.of("x")), "addAll(int)");
        assertGrowthRefused(() -> LIST.addFirst("x"), "addFirst");
        assertGrowthRefused(() -> LIST.addLast("x"), "addLast");
        assertGrowthRefused(() -> LIST.listIterator().add("x"), "listIterator.add");
        assertGrowthRefused(() -> LIST.subList(0, 0).add("x"), "add");
        assertGrowthRefused(() -> LIST.reversed().add("x"), "add");
        assertThat(LIST).isEmpty();
        assertThat(LIST.modCountForTest()).isZero();
    }

    @Test
    void theRefusalIsAnUnsupportedOperation() {
        assertThatThrownBy(() -> LIST.add("x")).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void operationsThatCannotChangeAnEmptyListAreNoOpsThatNeverWrite() {
        assertThat(LIST.remove("x")).isFalse();
        assertThat(LIST.removeIf(s -> true)).isFalse();
        assertThat(LIST.removeAll(List.of("x"))).isFalse();
        assertThat(LIST.retainAll(List.of("x"))).isFalse();
        assertThat(LIST.addAll(List.of())).isFalse();
        assertThat(LIST.addAll(0, List.of())).isFalse();
        LIST.clear();
        LIST.trimToSize();
        LIST.ensureCapacity(100);
        LIST.sort(null);
        LIST.replaceAll(s -> s + "!");
        LIST.subList(0, 0).clear();

        assertThat(LIST).isEmpty();
        assertThat(LIST.modCountForTest()).isZero();
    }

    @Test
    void viewsAreTheListItselfAndIteratorsAreEmpty() {
        assertThat(LIST.subList(0, 0)).isSameAs(LIST);
        assertThat(LIST.reversed()).isSameAs(LIST);

        Iterator<String> iterator = LIST.iterator();
        assertThat(iterator.hasNext()).isFalse();
        assertThatThrownBy(iterator::next).isExactlyInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(iterator::remove).isExactlyInstanceOf(IllegalStateException.class);

        ListIterator<String> listIterator = LIST.listIterator(0);
        assertThat(listIterator.hasPrevious()).isFalse();
        assertThat(listIterator.nextIndex()).isZero();
        assertThat(listIterator.previousIndex()).isEqualTo(-1);
        assertThatThrownBy(listIterator::previous).isExactlyInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(() -> listIterator.set("x")).isExactlyInstanceOf(IllegalStateException.class);
        assertThat(LIST.modCountForTest()).isZero();
    }

    /**
     * Diff gate r1 (agy, Opus): the read paths JavaParser and the JDK take through a node's list —
     * typed arrays, spliterators, copy constructors and the unmodifiable view {@code getChildNodes()}
     * returns — see an empty list and never write the shared one.
     */
    @Test
    void copiesTypedArraysAndViewsSeeAnEmptyListAndNeverWrite() {
        assertThat(LIST.toArray(String[]::new)).isEmpty();
        String[] sentinel = {"kept", "kept"};
        assertThat(LIST.toArray(sentinel)).isSameAs(sentinel);
        assertThat(sentinel[0]).isNull();
        assertThat(LIST.spliterator().tryAdvance(element -> { throw new AssertionError(element); })).isFalse();
        ArrayList<String> arrayCopy = new ArrayList<>(LIST);
        java.util.LinkedList<String> linkedCopy = new java.util.LinkedList<>(LIST);
        arrayCopy.add("grows");
        linkedCopy.add("grows");
        assertThat(arrayCopy).containsExactly("grows");
        assertThat(linkedCopy).containsExactly("grows");
        List<String> seen = new ArrayList<>();
        java.util.Collections.unmodifiableList(LIST).forEach(seen::add);
        assertThat(seen).isEmpty();
        assertThat(LIST).isEmpty();
        assertThat(LIST.modCountForTest()).isZero();
    }

    /** Opus diff review: a deserialized copy resolves to the shared instance. */
    @Test
    void deserializationResolvesToTheSharedInstance() throws Exception {
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        try (java.io.ObjectOutputStream out = new java.io.ObjectOutputStream(bytes)) {
            out.writeObject(LIST);
        }
        try (java.io.ObjectInputStream in = new java.io.ObjectInputStream(
                new java.io.ByteArrayInputStream(bytes.toByteArray()))) {
            assertThat(in.readObject()).isSameAs(CompactedEmptyList.INSTANCE);
        }
        assertThat(LIST.modCountForTest()).isZero();
    }

    @Test
    void cloneIsAnIndependentMutableArrayList() {
        Object copy = LIST.clone();

        assertThat(copy).isExactlyInstanceOf(ArrayList.class).isNotSameAs(LIST);
        @SuppressWarnings("unchecked")
        ArrayList<String> list = (ArrayList<String>) copy;
        list.add("x");
        assertThat(list).containsExactly("x");
        assertThat(LIST).isEmpty();
    }

    /**
     * The list is shared across extractor threads, so reads and no-ops from many threads at once must
     * never raise (including {@code ConcurrentModificationException}) and never move {@code modCount}.
     */
    @Test
    void concurrentReadsAndNoOpsNeverRaiseAndNeverWrite() throws Exception {
        List<Consumer<CompactedEmptyList<String>>> operations = List.of(
                l -> l.size(), l -> l.isEmpty(), l -> l.contains("x"), l -> l.indexOf("x"),
                l -> l.hashCode(), l -> l.equals(List.of()), l -> l.toString(), l -> l.stream().count(),
                l -> l.forEach(s -> { }), l -> l.toArray(), l -> l.remove("x"), l -> l.removeIf(s -> true),
                l -> l.removeAll(List.of("x")), l -> l.retainAll(List.of()), l -> l.clear(),
                l -> l.trimToSize(), l -> l.ensureCapacity(10), l -> l.sort(null),
                l -> l.replaceAll(s -> s), l -> l.iterator().hasNext());
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int thread = 0; thread < 8; thread++) {
                int offset = thread;
                futures.add(pool.submit(() -> {
                    for (int i = 0; i < 10_000; i++) {
                        operations.get((i + offset) % operations.size()).accept(LIST);
                    }
                }));
            }
            for (Future<?> future : futures) {
                future.get(60, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(LIST.modCountForTest()).isZero();
        assertThat(LIST).isEmpty();
    }

    private static void assertIndexOutOfBounds(Executable call) {
        assertThatThrownBy(call::execute).isInstanceOf(IndexOutOfBoundsException.class);
    }

    private static void assertGrowthRefused(Executable call, String operation) {
        assertThatThrownBy(call::execute)
                .isExactlyInstanceOf(CompactedTreeException.class)
                .hasMessage("parse-cache tree is compacted: " + operation + " on a shared empty list");
    }
}
