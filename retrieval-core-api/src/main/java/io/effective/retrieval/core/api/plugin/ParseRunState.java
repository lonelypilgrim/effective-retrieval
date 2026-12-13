package io.effective.retrieval.core.api.plugin;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Feature 241 (FR-003/SC-003, D3): the per-run, type-neutral shared-state holder threaded onto every
 * {@link ExtractionContext}/{@link LinkContext} so Java-aware extractors share ONE parse cache and
 * (P2) ONE bytecode-fact index across the indexing run instead of re-parsing each file per extractor.
 *
 * <p>This holder is intentionally OPAQUE: it stores arbitrary {@code Object} values keyed by string,
 * so {@code retrieval-core-api}/{@code -core-runtime} hold the parse cache without importing any
 * {@code com.github.javaparser}/{@code org.objectweb.asm} type. The {@code retrieval-java-parse}
 * library defines the concrete cache types and casts the stored values. This mirrors the existing
 * {@link io.effective.retrieval.core.api.version.FrameworkSelectionStore} per-run pattern: ONE
 * instance is created by the {@code IndexingCoordinator} and injected (via the setter) into every
 * context, so {@link LinkContext} (which {@code extends ExtractionContext}) inherits the single
 * accessor.
 *
 * <p>Concurrency: the coordinator's extractor loops are SEQUENTIAL, so this holder matches a
 * single-threaded access model (a plain {@link LinkedHashMap}); no concurrent-access contract is
 * implied. Identical input yields identical results.
 */
public final class ParseRunState {

    private final Map<String, Object> slots = new LinkedHashMap<>();

    /**
     * Feature 347 (FR-016): slots their owner declared transient. Core releases these at a defined
     * point in the run and never learns what any of them holds — the seam that creates a slot is the
     * only place that knows whether it outlives link extraction.
     */
    private final Set<String> transientSlots = new LinkedHashSet<>();

    /** Owner-supplied "empty yourself" actions for transient values core cannot drain generically. */
    private final Map<String, Consumer<Object>> releaseActions = new LinkedHashMap<>();

    private ParseRunState() {
    }

    /** Setter-injection default + coordinator factory: an empty, in-memory, single-threaded holder. */
    public static ParseRunState create() {
        return new ParseRunState();
    }

    /**
     * Returns the value stored under {@code key}, creating and storing it with {@code factory} on first
     * access. The library uses this to lazily install its parse cache / bytecode-fact index. The
     * returned value is the opaque library type; the caller casts it.
     */
    @SuppressWarnings("unchecked")
    public <T> T computeIfAbsent(String key, Supplier<T> factory) {
        if (key == null) {
            throw new IllegalArgumentException("key is required");
        }
        Object existing = slots.get(key);
        if (existing == null) {
            T created = factory.get();
            slots.put(key, created);
            return created;
        }
        return (T) existing;
    }

    /**
     * Like {@link #computeIfAbsent} but declares the slot <b>transient</b>: it holds state that does
     * not outlive link extraction, and core is free to drop it before the run's later phases.
     *
     * <p>Feature 347 exists because the parse cache and the bytecode fact index stayed live while
     * role assignment copied every artifact and link, doubling the peak. The declaration lives here,
     * at the creation site, rather than as a key core has to know: core calls
     * {@link #releaseTransient()} and learns nothing about what it released.
     */
    public <T> T computeIfAbsentTransient(String key, Supplier<T> factory) {
        return computeIfAbsentTransient(key, null, factory);
    }

    /**
     * As {@link #computeIfAbsentTransient(String, Supplier)}, with a release action the OWNER
     * supplies for state core cannot drain on its own.
     *
     * <p>Clearing a {@link Map} or {@link Collection} is something core can do generically, and it
     * does. Anything else — a bytecode fact index, say — is opaque here, and unbinding the slot frees
     * nothing while the owner still holds a field pointing at it. The owner therefore hands over a
     * one-line "empty yourself" action; core runs it without learning what it emptied.
     */
    public <T> T computeIfAbsentTransient(String key, Consumer<T> releaseAction, Supplier<T> factory) {
        T value = computeIfAbsent(key, factory);
        transientSlots.add(key);
        if (releaseAction != null) {
            @SuppressWarnings("unchecked")
            Consumer<Object> action = (Consumer<Object>) releaseAction;
            releaseActions.put(key, action);
        }
        return value;
    }

    /**
     * Drops every slot its owner declared transient. Released {@link Map}/{@link Collection} values
     * are also cleared, because an alias still holding a full collection (as {@code ParseService}
     * does with its cache) would keep the whole graph alive and free nothing.
     *
     * <p>Releasing twice, or with nothing bound, is a no-op.
     */
    public void releaseTransient() {
        for (String key : transientSlots) {
            Object value = slots.remove(key);
            Consumer<Object> action = releaseActions.get(key);
            if (action != null && value != null) {
                action.accept(value);
            } else if (value instanceof Map<?, ?> map) {
                map.clear();
            } else if (value instanceof Collection<?> collection) {
                collection.clear();
            }
        }
        transientSlots.clear();
        releaseActions.clear();
    }

    /** Returns the value stored under {@code key}, or {@code null} if none has been installed yet. */
    @SuppressWarnings("unchecked")
    public <T> T get(String key) {
        return (T) slots.get(key);
    }
}
