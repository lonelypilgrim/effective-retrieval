package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

/**
 * Feature 383 — the bound-project cache's policy: recency, drain order, peak occupancy, protection.
 *
 * <p><b>Every fixture here is shaped to separate implementations that a careless one would not.</b>
 * Three distinct wrong caches are all bounded and all evict:
 * an insertion-ordered one, an insert-then-evict one, and an evict-exactly-one one. A test whose
 * fixture cannot tell them apart from the right cache reports success either way, and this
 * repository has shipped that kind of guard before. Where a fixture exists only to create that
 * separation, the comment says so.
 *
 * <p>Services are identity tokens, not real ones: nothing here needs a Lucene index, and using one
 * would make the policy tests slow and their failures ambiguous. {@code RetrievalService.release()}
 * is exercised for real in {@code RetrievalServiceReleaseTest}.
 */
class BoundProjectServiceCacheTest {

    private static final Path A = Path.of("/tmp/er-383/a");
    private static final Path B = Path.of("/tmp/er-383/b");
    private static final Path C = Path.of("/tmp/er-383/c");
    private static final Path D = Path.of("/tmp/er-383/d");

    /** Records what the cache released, so "which entry was evicted" is an exact assertion. */
    private final List<RetrievalService> released = new ArrayList<>();
    private final Set<Path> pinned = new HashSet<>();

    private BoundProjectServiceCache cache(int capacity) {
        return new BoundProjectServiceCache(capacity, pinned::contains, released::add);
    }

    private static Function<Path, RetrievalService> newService() {
        return root -> new RetrievalService();
    }

    private static Path abs(Path p) {
        return p.toAbsolutePath().normalize();
    }

    // ── US2: the warm path the cache exists for ─────────────────────────────────

    @Test
    void repeated_binds_of_one_project_construct_exactly_one_service() {
        // SC-004. Arm B of the experiment: 16 binds of one project, 286 ms -> 4 ms, RSS +81 MB.
        BoundProjectServiceCache cache = cache(2);

        RetrievalService first = cache.computeIfAbsent(A, newService());
        for (int i = 0; i < 15; i++) {
            assertThat(cache.computeIfAbsent(A, newService())).isSameAs(first);
        }

        assertThat(cache.constructionCount()).isEqualTo(1);
        assertThat(released).isEmpty();
    }

    @Test
    void alternating_between_two_projects_constructs_exactly_two() {
        // SC-004, and the reason the capacity floor is 2 rather than 1: tracing a call from a
        // service into its library and back is the commonest navigation there is.
        BoundProjectServiceCache cache = cache(2);

        for (int i = 0; i < 10; i++) {
            cache.computeIfAbsent(A, newService());
            cache.computeIfAbsent(B, newService());
        }

        assertThat(cache.constructionCount()).isEqualTo(2);
        assertThat(released).isEmpty();
    }

    // ── US1: recency, and telling it apart from insertion order ────────────────

    @Test
    void a_hit_promotes_so_eviction_follows_use_and_not_insertion_order() {
        // FR-002, and THE fixture that distinguishes access order from insertion order. The naive
        // version — bind A, bind B, bind C, assert A evicted — is green under BOTH policies and
        // therefore tests nothing. Re-reading A before binding C is what separates them.
        BoundProjectServiceCache cache = cache(2);
        RetrievalService serviceA = cache.computeIfAbsent(A, newService());
        RetrievalService serviceB = cache.computeIfAbsent(B, newService());

        cache.computeIfAbsent(A, newService()); // hit: A is now the most recently USED
        cache.computeIfAbsent(C, newService());

        assertThat(cache.liveKeys()).containsExactly(abs(A), abs(C));
        assertThat(released)
                .as("FR-002: B was least recently USED, even though A was inserted first")
                .containsExactly(serviceB);
        assertThat(released).doesNotContain(serviceA);
    }

    @Test
    void an_evicted_project_is_reconstructed_on_the_next_bind() {
        // FR-005: eviction costs latency and nothing else.
        BoundProjectServiceCache cache = cache(2);
        RetrievalService original = cache.computeIfAbsent(A, newService());
        cache.computeIfAbsent(B, newService());
        cache.computeIfAbsent(C, newService()); // evicts A

        RetrievalService rebound = cache.computeIfAbsent(A, newService());

        assertThat(rebound).isNotSameAs(original);
        assertThat(cache.constructionCount()).isEqualTo(4);
        assertThat(cache.liveKeys()).containsExactly(abs(C), abs(A));
    }

    // ── SC-008: peak occupancy, sampled where it actually matters ──────────────

    @Test
    void peak_occupancy_during_a_bind_never_exceeds_capacity() {
        // SC-008(a). Sampled INSIDE the factory, because that is the instant arm A died: it was
        // not holding five services, it was constructing the fifth while four were resident.
        // constructionCount cannot see this — it is identical for insert-then-evict.
        BoundProjectServiceCache cache = cache(2);
        List<Integer> residentAtConstruction = new ArrayList<>();
        Function<Path, RetrievalService> sampling = root -> {
            residentAtConstruction.add(cache.size());
            return new RetrievalService();
        };

        cache.computeIfAbsent(A, sampling);
        cache.computeIfAbsent(B, sampling);
        cache.computeIfAbsent(C, sampling); // must drain to 1 BEFORE constructing
        cache.computeIfAbsent(D, sampling);

        assertThat(residentAtConstruction)
                .as("SC-008(a): resident + the one being built is never more than capacity")
                .containsExactly(0, 1, 1, 1);
    }

    @Test
    void an_overflow_drains_fully_on_the_next_miss_rather_than_one_at_a_time() {
        // SC-008(b), and the fixture needs TWO unprotected candidates. With only one, draining and
        // evicting-exactly-one both finish at capacity + 1 — indistinguishable, so a one-candidate
        // fixture would pass against the bug it exists to catch.
        BoundProjectServiceCache cache = cache(2);
        pinned.add(abs(A));
        pinned.add(abs(B));
        cache.computeIfAbsent(A, newService());
        cache.computeIfAbsent(B, newService());
        cache.computeIfAbsent(C, newService()); // FR-010 overflow: A and B are pinned
        assertThat(cache.size()).as("precondition: protection forced occupancy above capacity")
                .isEqualTo(3);

        pinned.clear(); // the jobs finish; now C and the rest are evictable
        cache.computeIfAbsent(D, newService());

        assertThat(cache.size())
                .as("SC-008(b): the drain removes EVERY extra, not one — evict-one stays at 3")
                .isEqualTo(2);
    }

    // ── US3: protection ────────────────────────────────────────────────────────

    @Test
    void a_protected_least_recently_used_entry_is_skipped_not_stopped_at() {
        // US3 AS1. "Stop when the eldest is pinned" satisfies a careless reading of the drain rule
        // and overflows the cache while B is sitting there evictable.
        BoundProjectServiceCache cache = cache(2);
        RetrievalService serviceA = cache.computeIfAbsent(A, newService());
        RetrievalService serviceB = cache.computeIfAbsent(B, newService());
        pinned.add(abs(A)); // the eldest is now protected

        cache.computeIfAbsent(C, newService());

        assertThat(released)
                .as("US3 AS1: eviction falls through to the next unprotected candidate")
                .containsExactly(serviceB);
        assertThat(cache.liveKeys()).containsExactly(abs(A), abs(C));
        assertThat(released).doesNotContain(serviceA);
        assertThat(cache.size()).as("skipping keeps the bound; stopping would have overflowed")
                .isEqualTo(2);
    }

    @Test
    void when_every_entry_is_protected_the_bind_still_succeeds_and_the_bound_yields() {
        // SC-010 / FR-010. Refusing the bind or evicting a live index would both be worse than the
        // defect being fixed: the crash is at least immediate and honest, whereas a released index
        // under a live read is a wrong answer on an unrelated call.
        BoundProjectServiceCache cache = cache(2);
        RetrievalService serviceA = cache.computeIfAbsent(A, newService());
        RetrievalService serviceB = cache.computeIfAbsent(B, newService());
        pinned.add(abs(A));
        pinned.add(abs(B));

        RetrievalService serviceC = cache.computeIfAbsent(C, newService());

        assertThat(serviceC).isNotNull();
        assertThat(cache.size()).isEqualTo(3);
        assertThat(released).as("FR-003 outranks the bound: nothing protected was released").isEmpty();
        assertThat(cache.computeIfAbsent(A, newService()))
                .as("SC-010: the protected services still serve afterwards").isSameAs(serviceA);
        assertThat(cache.computeIfAbsent(B, newService())).isSameAs(serviceB);
    }

    @Test
    void overflow_is_bounded_by_the_protected_set_not_by_projects_ever_seen() {
        // The honest limit of FR-010, asserted rather than asserted-about: with two pins, binding
        // six more projects settles at protected + capacity - 1, not at eight.
        BoundProjectServiceCache cache = cache(2);
        cache.computeIfAbsent(A, newService());
        cache.computeIfAbsent(B, newService());
        pinned.add(abs(A));
        pinned.add(abs(B));

        for (int i = 0; i < 6; i++) {
            cache.computeIfAbsent(Path.of("/tmp/er-383/transient-" + i), newService());
        }

        assertThat(cache.size())
                .as("two pinned + one transient — not one entry per project ever bound")
                .isEqualTo(3);
        assertThat(cache.liveKeys()).contains(abs(A), abs(B));
    }

    // ── Identity and failure handling ──────────────────────────────────────────

    @Test
    void a_service_handed_to_another_thread_is_not_evicted_underneath_it() throws Exception {
        // THE hole the final review found, and the reason "dispatch is serialized" was not the
        // safety argument it looked like. The index thread is pinned as a VICTIM; nothing stopped
        // it being the EVICTOR of an entry the dispatch thread was still using.
        //
        // The real sequence: switchProject takes a service from the cache and then runs
        // loadStoredIndex — a full Lucene open and snapshot parse — BEFORE assigning
        // activeProjectRoot. For that whole parse the incoming project is resident and unprotected.
        // A background index binding one more project drains, skips the still-active old project,
        // and releases the very service switchProject is about to install. The facade then holds a
        // released service and every later read answers empty, with no exception and no diagnostic.
        BoundProjectServiceCache cache = cache(2);
        pinned.add(abs(A)); // A is still the ACTIVE project during the switch
        cache.computeIfAbsent(A, newService());

        // "Dispatch thread": takes B and is still using it (mid loadStoredIndex).
        RetrievalService inFlight = cache.computeIfAbsent(B, newService());

        // "Index thread": binds C while the dispatch thread is still holding B.
        Thread indexThread = new Thread(() -> cache.computeIfAbsent(C, newService()));
        indexThread.start();
        indexThread.join();

        assertThat(released)
                .as("the service the other thread is holding must not be released underneath it")
                .doesNotContain(inFlight);
        assertThat(cache.liveKeys())
                .as("B is still resident; the bound yields instead, exactly as it does for a pin")
                .contains(abs(B));
    }

    @Test
    void a_hand_out_record_stops_protecting_once_the_work_is_released() throws Exception {
        // The defect the FIRST version of the hand-out fix introduced, and the reason a pin has to
        // be released rather than merely replaced. A thread that finishes and goes idle kept its
        // last root protected for as long as it lived. With one background index thread that means
        // one completed reindex permanently reserves a slot — and at the capacity of 2 a 4 GB heap
        // derives, that leaves ONE usable slot, so alternating between two projects reconstructs on
        // every switch. The fix for one race had recreated the US2 failure the floor exists for.
        //
        // The worker STAYS ALIVE after releasing, which is the whole point: the index thread lives
        // on in its executor between jobs. A first version of this test let the worker die, and the
        // dead-thread reaping in heldByAnotherThread then cleared the record for it — so the test
        // passed even with releaseHandedOut() stubbed to nothing. Running the sabotage is what
        // exposed that; reading the test did not.
        BoundProjectServiceCache cache = cache(2);
        java.util.concurrent.CountDownLatch bound = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch mayExit = new java.util.concurrent.CountDownLatch(1);
        Thread worker = new Thread(() -> {
            cache.computeIfAbsent(A, newService());
            cache.releaseHandedOut(); // what runIndex's finally does when a job completes
            bound.countDown();
            try {
                mayExit.await(); // and then the thread goes idle, still alive
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        worker.start();
        bound.await();

        // The main thread now uses its whole capacity; A must be evictable.
        cache.computeIfAbsent(B, newService());
        cache.computeIfAbsent(C, newService());
        cache.computeIfAbsent(B, newService());
        cache.computeIfAbsent(C, newService());

        assertThat(cache.liveKeys())
                .as("the released root is gone; the two live ones fill the cache")
                .containsExactly(abs(B), abs(C));
        assertThat(cache.constructionCount())
                .as("US2 survives: B and C are constructed once each, not on every alternation")
                .isEqualTo(3);
        mayExit.countDown();
        worker.join();
    }

    @Test
    void the_protection_holds_while_the_other_thread_is_still_inside_its_use() throws Exception {
        // The companion to the release test, and the reason the original race test was not enough:
        // it joined the helper before asserting, so it could have passed on a record left behind by
        // a dead thread rather than on a live claim. Here the helper is parked INSIDE its use when
        // the evicting bind happens.
        BoundProjectServiceCache cache = cache(2);
        pinned.add(abs(A));
        cache.computeIfAbsent(A, newService());

        java.util.concurrent.CountDownLatch holding = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch mayFinish = new java.util.concurrent.CountDownLatch(1);
        RetrievalService[] held = new RetrievalService[1];
        Thread other = new Thread(() -> {
            held[0] = cache.computeIfAbsent(B, newService());
            holding.countDown();
            try {
                mayFinish.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            cache.releaseHandedOut();
        });
        other.start();
        holding.await();

        cache.computeIfAbsent(C, newService()); // evicting bind, while the other thread is mid-use

        assertThat(released)
                .as("a live holder's service is not released underneath it")
                .doesNotContain(held[0]);
        mayFinish.countDown();
        other.join();
    }

    @Test
    void a_thread_does_not_protect_its_own_previous_root_forever() {
        // The other half of the rule. If the hand-out record protected the CALLING thread's entry
        // too, a single-threaded server would permanently lose one slot: every bind would refuse to
        // evict the root it bound last, and at capacity 2 that leaves exactly one usable slot.
        BoundProjectServiceCache cache = cache(2);

        cache.computeIfAbsent(A, newService());
        cache.computeIfAbsent(B, newService());
        cache.computeIfAbsent(C, newService());
        cache.computeIfAbsent(D, newService());

        assertThat(cache.size())
                .as("one thread binding repeatedly still uses its whole capacity")
                .isEqualTo(2);
        assertThat(cache.liveKeys()).containsExactly(abs(C), abs(D));
    }

    @Test
    void equivalent_spellings_of_one_root_share_one_entry() {
        // C7. Not every call site normalizes before the lookup, so the cache does it itself;
        // otherwise one project could occupy two slots and pay twice for the same index.
        BoundProjectServiceCache cache = cache(2);

        RetrievalService first = cache.computeIfAbsent(Path.of("/tmp/er-383/a"), newService());
        RetrievalService viaDotSegments =
                cache.computeIfAbsent(Path.of("/tmp/er-383/x/../a"), newService());

        assertThat(viaDotSegments).isSameAs(first);
        assertThat(cache.constructionCount()).isEqualTo(1);
        assertThat(cache.liveKeys()).containsExactly(abs(A));
    }

    @Test
    void a_release_that_throws_does_not_fail_the_bind_that_triggered_it() {
        // C8. The entry is gone from the cache either way; failing the caller's bind because a
        // directory refused to close turns housekeeping into a user-visible error.
        BoundProjectServiceCache cache = new BoundProjectServiceCache(2, pinned::contains,
                service -> {
                    throw new IllegalStateException("release failed");
                });
        cache.computeIfAbsent(A, newService());
        cache.computeIfAbsent(B, newService());

        assertThatCode(() -> cache.computeIfAbsent(C, newService())).doesNotThrowAnyException();

        assertThat(cache.liveKeys()).containsExactly(abs(B), abs(C));
        assertThat(cache.size()).as("the eviction still happened").isEqualTo(2);
    }

    @Test
    void the_constructor_refuses_to_be_configured_below_the_behavioural_floor() {
        // Defence in depth with BoundProjectCapacity: a capacity of 1 or 0 arriving here from a
        // future caller must not silently disable US2's alternation.
        BoundProjectServiceCache one = new BoundProjectServiceCache(1, pinned::contains, released::add);
        BoundProjectServiceCache zero = new BoundProjectServiceCache(0, pinned::contains, released::add);

        assertThat(one.capacity()).isEqualTo(2);
        assertThat(zero.capacity()).isEqualTo(2);
    }
}
