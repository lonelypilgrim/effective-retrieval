package io.effective.retrieval.mcp;

import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Feature 383 (FR-001…FR-010): the bound-project cache, with a capacity and a release path.
 *
 * <p><b>What it replaces.</b> {@code McpRetrievalFacade} held
 * {@code Map<Path, RetrievalService> boundServices = new ConcurrentHashMap<>()}, written from
 * sixteen call sites and never read for eviction. Benchmark run {@code full-001} recorded
 * <b>41 server deaths across 1,159 binds (3.5%)</b>; a two-arm experiment attributed all of them:
 * distinct binds retained ~1 GB each and released nothing, while sixteen repeat binds of one
 * project cost 81 MB total and fell from 286 ms to 4 ms.
 *
 * <p><b>Arm B is why this is a bound and not a deletion.</b> The cache is doing real work. Removing
 * it would fix the crash and make every project switch pay a full Lucene open and snapshot parse.
 *
 * <h2>The order inside a miss is the feature</h2>
 *
 * Drain, then construct, then insert. Two plausible alternatives are both <b>bounded caches that
 * evict</b>, and both are wrong:
 *
 * <ul>
 *   <li><b>Insert then evict</b> — what {@code LinkedHashMap.removeEldestEntry} does. Peak
 *       occupancy becomes {@code capacity + 1}, which is exactly the state arm A died in: it was
 *       not holding five services, it was <em>constructing</em> the fifth while four were still
 *       resident. This passes every size assertion taken after the fact.</li>
 *   <li><b>Evict exactly one per miss</b> — cannot recover from an FR-010 overflow. Once protection
 *       has pushed occupancy to {@code capacity + 1}, one-out-one-in holds it there for the life of
 *       the process. Hence a {@code while} loop, not an {@code if}.</li>
 * </ul>
 *
 * <p>Eviction takes the least-recently-used <b>unprotected</b> entry, scanning past protected ones
 * in recency order rather than stopping at the first — stopping would overflow the cache while
 * evictable entries were still sitting in it.
 *
 * <h2>Protection, and the one hole in it</h2>
 *
 * An entry is protected while it is the active project, has an index job in flight, or was the last
 * root handed to another live thread. The predicate is supplied by the facade and takes no monitor,
 * so the cache monitor is never coupled to the async coordinator's.
 *
 * <p><b>A correction worth reading before trusting the third clause.</b> An earlier version of this
 * class had only the first two, and argued that "a caller already holds this reference" was covered
 * because dispatch is serialized and the only other concurrent user, the index thread, is pinned.
 * That argument is wrong: the index thread is pinned as a <em>victim</em>, not as an
 * <em>evictor</em>. Its own {@code computeIfAbsent} drains, and could release an entry the dispatch
 * thread was in the middle of using — most damagingly the project {@code switchProject} is binding,
 * which is resident and unprotected for the whole of its {@code loadStoredIndex}. Hence
 * {@code handedOut}. The lesson generalises: "the other thread is protected" is not the same claim
 * as "the other thread cannot hurt me".
 *
 * <p>Not thread-safe by field type but by monitor: every mutating path holds this object's lock,
 * including the factory call. That serializes binds, which costs nothing given dispatch is already
 * serialized, and it is what makes "drain, then construct" atomic with respect to a concurrent
 * reader.
 */
final class BoundProjectServiceCache {

    private final int capacity;
    private final Predicate<Path> protectedRoots;
    private final Consumer<RetrievalService> release;

    /**
     * Access-ordered, so a cache <em>hit</em> promotes an entry (FR-002). Insertion order would
     * evict the project an agent keeps returning to in favour of one it touched once — and the
     * difference is invisible to any test whose fixture never re-reads an entry before evicting.
     */
    private final Map<Path, RetrievalService> entries = new LinkedHashMap<>(16, 0.75f, true);

    private int constructionCount;

    /**
     * The root each thread most recently received from {@link #computeIfAbsent}, and therefore may
     * still be using.
     *
     * <p><b>This closes a hole the first version of this class left open, and the argument that
     * covered it was wrong.</b> The design note said the only concurrent user was the index thread
     * and that thread is pinned — but it is pinned as a <em>victim</em>, not as an <em>evictor</em>.
     * Nothing stopped the index thread's drain from releasing an entry the dispatch thread was
     * holding. The window is real and long: {@code switchProject} takes the service from this cache
     * and then runs {@code loadStoredIndex} — a full Lucene open and snapshot parse — before
     * assigning {@code activeProjectRoot}, so during that whole parse the incoming project is
     * resident, unprotected, and evictable. Releasing it there leaves the facade holding a
     * released service and every later read silently answering empty.
     *
     * <p>Call sites take one service and use it before taking another, so "the last root handed to
     * a thread" is exactly the set that thread might still be touching. A thread's entry is
     * replaced on its next lookup and never accumulates beyond one per thread.
     *
     * <p><b>A record must be RELEASED when the work ends, not left to be replaced.</b> The first
     * version of this map only ever overwrote entries, and that was a second defect rather than a
     * lesser one: a thread that finishes its work and goes idle kept its last root pinned for as
     * long as it lived. With the single background index thread this project runs, one completed
     * {@code reindex} permanently reserved a slot — and at the capacity of 2 that a 4 GB heap
     * derives, that leaves exactly ONE usable slot, so alternating between two projects
     * reconstructs a service on every switch. That is precisely the US2 failure the capacity floor
     * exists to prevent, reintroduced by the fix for a different bug. {@link #releaseHandedOut()}
     * is called from the {@code finally} of every operation that owns a window.
     *
     * <p><b>Feature 443 (SVC-08): the record holds the owner {@link Thread} itself</b>, and liveness
     * is {@code owner.isAlive()}. The earlier lookup streamed the JVM-wide map of every thread's
     * stack. That omits virtual threads, so a live virtual holder read as dead and its root was
     * released underneath it, and it took a global {@code ThreadDump} safepoint on every check (measured in
     * {@code specs/443-service-publication-liveness/evidence/liveness-latency.json}).
     */
    private final Map<Long, HandOut> handedOut = new java.util.concurrent.ConcurrentHashMap<>();

    /** The thread a root was last handed to, and that root. At most one per thread. */
    private record HandOut(Thread owner, Path root) { }

    BoundProjectServiceCache(int capacity, Predicate<Path> protectedRoots,
            Consumer<RetrievalService> release) {
        this.capacity = Math.max(BoundProjectCapacity.MIN_CAPACITY, capacity);
        this.protectedRoots = protectedRoots == null ? root -> false : protectedRoots;
        this.release = release == null ? service -> { } : release;
    }

    /**
     * The bound project for {@code root}, constructing and caching one if it is not resident.
     *
     * <p>Shaped like the {@code Map.computeIfAbsent} it replaces so that each of the sixteen call
     * sites changes by one token — but deliberately <b>not</b> implemented with it: mutating a
     * {@link LinkedHashMap} from inside its own mapping function is undefined, and the eviction has
     * to happen before the factory runs rather than during it.
     *
     * @param root    the project root; normalized here, so two spellings of one project cannot
     *                become two resident copies
     * @param factory constructs a service for a root. Runs under this cache's monitor, which is
     *                safe because {@code RetrievalRuntimeFactory.create} is pure construction with
     *                no callback into the facade.
     */
    synchronized RetrievalService computeIfAbsent(Path root,
            Function<Path, RetrievalService> factory) {
        Path key = normalize(root);
        // Recorded BEFORE the drain, so this call's own root is never a victim of its own drain,
        // and so a concurrent drain on another thread can already see it.
        Thread caller = Thread.currentThread();
        handedOut.put(caller.threadId(), new HandOut(caller, key));
        RetrievalService existing = entries.get(key); // a get() on an access-ordered map promotes
        if (existing != null) {
            return existing;
        }
        drain();
        RetrievalService created = factory.apply(key);
        constructionCount++;
        entries.put(key, created);
        return created;
    }

    /**
     * Evict and release unprotected entries until there is room for one more, or until nothing is
     * evictable.
     *
     * <p>Terminating on "nothing evictable" rather than forcing the bound is FR-003 outranking
     * FR-001: evicting a project that is being read or indexed would replace an immediate, honest
     * crash with a wrong answer on an unrelated call. The resulting overflow is bounded by the
     * number of concurrently in-flight operations — not by the number of projects ever seen — and
     * drains on the next miss that finds candidates.
     */
    private void drain() {
        while (entries.size() >= capacity) {
            Path victim = leastRecentlyUsedUnprotected();
            if (victim == null) {
                return; // FR-010: every resident entry is in use; exceed the bound rather than lie.
            }
            RetrievalService evicted = entries.remove(victim);
            releaseQuietly(evicted);
        }
    }

    /**
     * The eldest entry that is not protected — <b>skipping</b> protected ones rather than stopping
     * at the first, which is US3 AS1: a pinned least-recently-used entry must not shield the
     * evictable entries behind it.
     */
    private Path leastRecentlyUsedUnprotected() {
        long self = Thread.currentThread().threadId();
        for (Path candidate : entries.keySet()) { // access-order iteration: eldest first
            if (protectedRoots.test(candidate) || heldByAnotherThread(candidate, self)) {
                continue;
            }
            return candidate;
        }
        return null;
    }

    /**
     * True when some OTHER thread was last handed this root and may still be using it.
     *
     * <p>The calling thread's own entry is excluded as a defence. Today a miss drain cannot reach it:
     * record-before-drain has already replaced the caller's previous root with the root it is
     * binding, which is not resident yet. A caller must never protect a root from itself.
     */
    private boolean heldByAnotherThread(Path candidate, long self) {
        for (Map.Entry<Long, HandOut> entry : handedOut.entrySet()) {
            HandOut handOut = entry.getValue(); // read once: the remove below targets this instance
            // The self check is a defence, not a filter a miss drain reaches: the caller's own record
            // names the root it is binding, which is not resident yet.
            if (entry.getKey() == self || !candidate.equals(handOut.root())) {
                continue;
            }
            if (!handOut.owner().isAlive()) {
                // A record whose owner has died protects nothing and would otherwise be immortal.
                // This also stops a test that hands a root to a helper thread from passing merely
                // because the helper's id lingers in the map after it ends. Value-conditional, so
                // a record re-put concurrently is never reaped by mistake.
                handedOut.remove(entry.getKey(), handOut);
                continue;
            }
            return true;
        }
        return false;
    }

    /**
     * Release this thread's hand-out record. Called from the {@code finally} of the operations that
     * own a use window, so an idle thread pins nothing.
     */
    void releaseHandedOut() {
        handedOut.remove(Thread.currentThread().threadId());
    }

    /**
     * The eviction is already committed by the time this runs and there is no state to roll back
     * to, so a release that throws must not prevent the bind that triggered it (C8).
     */
    private void releaseQuietly(RetrievalService service) {
        if (service == null) {
            return;
        }
        try {
            release.accept(service);
        } catch (RuntimeException ignored) {
            // The entry is gone from the cache either way; failing the caller's bind because a
            // directory refused to close would turn a housekeeping failure into a user-visible one.
        }
    }

    private static Path normalize(Path root) {
        return root.toAbsolutePath().normalize();
    }

    /** Resident entries. May exceed {@link #capacity()} — see {@link #drain()}. */
    synchronized int size() {
        return entries.size();
    }

    int capacity() {
        return capacity;
    }

    /**
     * How many services this cache has constructed. SC-004's metric.
     *
     * <p><b>Not SC-008's.</b> This count is identical under insert-then-evict and
     * evict-then-insert, so a peak-occupancy assertion written against it cannot fail on the
     * ordering that reproduces the measured crash. Peak is sampled inside the factory instead.
     */
    synchronized int constructionCount() {
        return constructionCount;
    }

    /** Resident keys, eldest first. Exposed so tests can assert exactly which entry survived. */
    synchronized List<Path> liveKeys() {
        return new ArrayList<>(entries.keySet());
    }
}
