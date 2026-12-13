package io.effective.retrieval.core.runtime.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.index.Fixture502;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.index.RecordingGraphSnapshotStore;
import java.lang.ref.WeakReference;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.RecordComponent;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 502 (FR-003, US2 AS2): after a FRESH re-index returns, neither the service nor its coordinator
 * keeps the run's in-memory snapshot. The server is long-lived, and a snapshot kept "for the summary"
 * would be the retained-graph defect feature 383 removed.
 *
 * <p>The primary assertion is deterministic. It reflectively scans every instance and static field of
 * {@link RetrievalService} and {@link IndexingCoordinator}, superclasses included, one level into
 * collections, maps, arrays, atomic references and record components (so a kept
 * {@link IndexingCoordinator.IndexRun} is found too), for a reference {@code ==} the run's snapshot. No field is excluded. A
 * {@link WeakReference} check runs as a secondary signal only, because GC timing is not a contract.
 */
class ValidationSummaryRetentionTest {

    @TempDir
    Path root;

    @Test
    void noFieldOfTheServiceOrTheCoordinatorRetainsTheRunsSnapshot() throws Exception {
        Fixture502 fixture = new Fixture502(root);
        RetrievalService service = fixture.service(new RecordingGraphSnapshotStore());

        RetrievalStatus status = service.indexProjectForced(root);

        assertThat(status.freshness()).isEqualTo("FRESH");
        assertThat(status.validationSummary()).isNotNull();
        GraphSnapshot built = fixture.coordinatorStore.takeLastSaved();
        assertThat(built).as("the run built and saved a snapshot").isNotNull();
        assertThat(holders(service, built)).as("RetrievalService fields holding the run's snapshot").isEmpty();
        assertThat(holders(fixture.coordinator, built))
                .as("IndexingCoordinator fields holding the run's snapshot").isEmpty();
        assertThat(staticHolders(RetrievalService.class, built)).isEmpty();
        assertThat(staticHolders(IndexingCoordinator.class, built)).isEmpty();

        WeakReference<GraphSnapshot> weak = new WeakReference<>(built);
        built = null;
        boolean collected = collect(weak);
        System.out.println("[502 retention] weak reference to the run's snapshot collected: " + collected);
    }

    /** The scan finds a planted reference: proof that it can see one at all (not vacuous). */
    @Test
    void theScanFindsAPlantedReference() throws Exception {
        Object marker = new Object();
        Holder holder = new Holder(List.of("x", marker), new Object[] {marker}, Map.of("k", marker), marker,
                new Boxed("y", marker), new AtomicReference<>(marker), new Boxed("z", "not it"),
                new Boxed(List.of("w", marker), "v"));

        assertThat(holders(holder, marker))
                .containsExactlyInAnyOrder("list", "array", "map", "direct", "record", "atomic", "nested");
    }

    /** A kept {@code IndexRun} is a record holding the snapshot: the scan must look inside it. */
    @Test
    void theScanFindsTheSnapshotInsideAKeptIndexRun() throws Exception {
        Fixture502 fixture = new Fixture502(root);
        fixture.service(new RecordingGraphSnapshotStore()).indexProjectForced(root);
        GraphSnapshot built = fixture.coordinatorStore.takeLastSaved();
        KeepsARun keeper = new KeepsARun(new IndexingCoordinator.IndexRun(null, built));

        assertThat(holders(keeper, built)).containsExactly("lastRun");
    }

    private record Holder(List<Object> list, Object[] array, Map<String, Object> map, Object direct, Boxed record,
            AtomicReference<Object> atomic, Boxed miss, Boxed nested) {
    }

    private record Boxed(Object first, Object second) {
    }

    private record KeepsARun(IndexingCoordinator.IndexRun lastRun) {
    }

    private static List<String> holders(Object owner, Object target) throws IllegalAccessException {
        List<String> found = new ArrayList<>();
        for (Class<?> type = owner.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers()) || field.getType().isPrimitive()) {
                    continue;
                }
                field.setAccessible(true);
                if (references(field.get(owner), target)) {
                    found.add(field.getName());
                }
            }
        }
        return found;
    }

    private static List<String> staticHolders(Class<?> type, Object target) throws IllegalAccessException {
        List<String> found = new ArrayList<>();
        for (Field field : type.getDeclaredFields()) {
            if (!Modifier.isStatic(field.getModifiers()) || field.getType().isPrimitive()) {
                continue;
            }
            field.setAccessible(true);
            if (references(field.get(null), target)) {
                found.add(field.getName());
            }
        }
        return found;
    }

    /**
     * {@code value} is {@code target}, or holds it one level down: in a collection, map, array or atomic
     * reference, or as a record component (itself, or inside a collection, map or array component).
     */
    private static boolean references(Object value, Object target) {
        if (value == null) {
            return false;
        }
        if (value == target || contains(value, target)) {
            return true;
        }
        if (value instanceof Record record) {
            for (RecordComponent component : record.getClass().getRecordComponents()) {
                Object part = component(record, component);
                if (part == target || (part != null && contains(part, target))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Object component(Record record, RecordComponent component) {
        try {
            Method accessor = component.getAccessor();
            if (!accessor.canAccess(record)) {
                accessor.setAccessible(true); // fails loudly on an encapsulated JDK record, never skips it
            }
            return accessor.invoke(record);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException(ex);
        }
    }

    /** {@code value} is a collection, map, array or atomic reference that holds {@code target} directly. */
    private static boolean contains(Object value, Object target) {
        if (value instanceof AtomicReference<?> atomic) {
            return atomic.get() == target;
        }
        if (value instanceof Collection<?> collection) {
            return collection.stream().anyMatch(item -> item == target);
        }
        if (value instanceof Map<?, ?> map) {
            return map.keySet().stream().anyMatch(key -> key == target)
                    || map.values().stream().anyMatch(item -> item == target);
        }
        if (value.getClass().isArray() && !value.getClass().getComponentType().isPrimitive()) {
            for (int i = 0; i < Array.getLength(value); i++) {
                if (Array.get(value, i) == target) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean collect(WeakReference<?> weak) throws InterruptedException {
        for (int attempt = 0; attempt < 5 && weak.get() != null; attempt++) {
            System.gc();
            Thread.sleep(20);
        }
        return weak.get() == null;
    }
}
