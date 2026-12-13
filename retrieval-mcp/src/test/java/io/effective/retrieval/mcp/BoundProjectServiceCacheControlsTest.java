package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 383 (NC-001, SC-007) — the negative controls, as executable code rather than a promise.
 *
 * <p><b>Why this file exists.</b> A guard that cannot fail is not a guard, and the three most
 * plausible wrong implementations of this cache are all <em>bounded caches that evict</em>. They
 * pass any test whose fixture never re-reads an entry before evicting, never samples occupancy
 * during construction, or never overflows with more than one unprotected candidate. Running the
 * sabotages by hand proves that once; this file proves it on every build.
 *
 * <p>Each test below builds the wrong cache, drives it through the same fixture
 * {@code BoundProjectServiceCacheTest} uses for the corresponding property, and asserts the wrong
 * answer. If a future change made the real cache behave like one of these, the paired test in that
 * class fails — and if someone weakened that fixture so it no longer discriminates, the assertion
 * here would start describing the real behaviour too, which is the signal to look.
 *
 * <p>Controls 2 (a no-op release) is exercised where the release actually happens:
 * {@code LuceneArtifactSearchCloseTest} and {@code RetrievalServiceReleaseTest}.
 */
class BoundProjectServiceCacheControlsTest {

    private static final Path A = Path.of("/tmp/er-383-nc/a");
    private static final Path B = Path.of("/tmp/er-383-nc/b");
    private static final Path C = Path.of("/tmp/er-383-nc/c");
    private static final Path D = Path.of("/tmp/er-383-nc/d");

    private static Path abs(Path p) {
        return p.toAbsolutePath().normalize();
    }

    // ── Control 1: unbounded — the defect itself ────────────────────────────────

    @Test
    void control1_an_unbounded_cache_grows_without_limit_where_the_real_one_holds_at_capacity() {
        // The shipped behaviour before this feature: 41 server deaths in 1,159 binds.
        Map<Path, RetrievalService> unbounded = new java.util.HashMap<>();
        BoundProjectServiceCache real = new BoundProjectServiceCache(2, root -> false, service -> { });

        for (int i = 0; i < 20; i++) {
            Path root = Path.of("/tmp/er-383-nc/p" + i);
            unbounded.computeIfAbsent(abs(root), key -> new RetrievalService());
            real.computeIfAbsent(root, key -> new RetrievalService());
        }

        assertThat(unbounded).as("one entry per project ever bound — this is the OOM").hasSize(20);
        assertThat(real.size()).as("the real cache holds at the bound").isEqualTo(2);
    }

    // ── Control 4: capacity 1 — bounded, and useless ────────────────────────────

    @Test
    void control4_capacity_one_destroys_the_alternation_the_cache_exists_for() {
        // A capacity of 1 satisfies FR-001 completely. It also makes every switch between two
        // projects a full Lucene open and snapshot parse — the 4 ms rebind becomes 286 ms again.
        // This is why FR-007's floor is behavioural, not a memory calculation.
        BoundProjectServiceCache floored = new BoundProjectServiceCache(2, root -> false, s -> { });
        List<RetrievalService> unflooredReleases = new ArrayList<>();
        Map<Path, RetrievalService> capacityOne = new LinkedHashMap<>();

        int unflooredConstructions = 0;
        for (int i = 0; i < 10; i++) {
            for (Path root : List.of(A, B)) {
                floored.computeIfAbsent(root, key -> new RetrievalService());
                if (!capacityOne.containsKey(abs(root))) {
                    if (!capacityOne.isEmpty()) {
                        unflooredReleases.addAll(capacityOne.values());
                        capacityOne.clear();
                    }
                    capacityOne.put(abs(root), new RetrievalService());
                    unflooredConstructions++;
                }
            }
        }

        assertThat(floored.constructionCount())
                .as("SC-004: at capacity 2 the alternation is free after the first two binds")
                .isEqualTo(2);
        assertThat(unflooredConstructions)
                .as("at capacity 1 every single switch pays a full index re-read")
                .isEqualTo(20);
    }

    // ── Control 5: insert-then-evict — bounded, and reproduces the death ────────

    @Test
    void control5_insert_then_evict_peaks_one_above_capacity_which_is_where_arm_A_died() {
        // LinkedHashMap.removeEldestEntry is the idiomatic bounded cache, and it evicts AFTER the
        // insertion. Arm A was not holding five services; it was constructing the fifth while four
        // were resident, at 4,339 MB RSS on a 4 GB heap. Every post-hoc size assertion passes here.
        List<Integer> insertThenEvictPeaks = new ArrayList<>();
        Map<Path, RetrievalService> naive = new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<Path, RetrievalService> eldest) {
                return size() > 2;
            }
        };
        for (Path root : List.of(A, B, C, D)) {
            insertThenEvictPeaks.add(naive.size() + 1); // resident + the one being constructed
            naive.put(abs(root), new RetrievalService());
        }

        BoundProjectServiceCache real = new BoundProjectServiceCache(2, root -> false, s -> { });
        List<Integer> realPeaks = new ArrayList<>();
        for (Path root : List.of(A, B, C, D)) {
            real.computeIfAbsent(root, key -> {
                realPeaks.add(real.size() + 1);
                return new RetrievalService();
            });
        }

        assertThat(insertThenEvictPeaks)
                .as("SC-008(a) violated: peak reaches capacity + 1 on every miss after the first")
                .containsExactly(1, 2, 3, 3);
        assertThat(realPeaks)
                .as("the real cache drains first, so peak never exceeds capacity")
                .containsExactly(1, 2, 2, 2);
        assertThat(naive).as("and its post-hoc size is indistinguishable from correct").hasSize(2);
    }

    // ── Control 6: evict exactly one — bounded, evicts first, still wrong ───────

    @Test
    void control6_evicting_exactly_one_never_recovers_from_an_overflow() {
        // The subtlest of the three: it is bounded AND it evicts before constructing, so it passes
        // controls 1 and 5. It cannot drain, so once protection has pushed occupancy to
        // capacity + 1 it stays there for the life of the process.
        Set<Path> pinned = new HashSet<>(List.of(abs(A), abs(B)));
        Map<Path, RetrievalService> evictOne = new LinkedHashMap<>(16, 0.75f, true);
        BoundProjectServiceCache real = new BoundProjectServiceCache(2, pinned::contains, s -> { });

        for (Path root : List.of(A, B, C)) {
            if (evictOne.size() >= 2) { // `if`, not `while` — the whole sabotage
                evictOne.keySet().stream().filter(k -> !pinned.contains(k)).findFirst()
                        .ifPresent(evictOne::remove);
            }
            evictOne.put(abs(root), new RetrievalService());
            real.computeIfAbsent(root, key -> new RetrievalService());
        }
        assertThat(evictOne).as("both overflow while A and B are pinned").hasSize(3);
        assertThat(real.size()).isEqualTo(3);

        pinned.clear(); // the index jobs finish; everything is evictable again
        if (evictOne.size() >= 2) {
            evictOne.keySet().stream().filter(k -> !pinned.contains(k)).findFirst()
                    .ifPresent(evictOne::remove);
        }
        evictOne.put(abs(D), new RetrievalService());
        real.computeIfAbsent(D, key -> new RetrievalService());

        assertThat(evictOne)
                .as("SC-008(b) violated: one out, one in — stuck at capacity + 1 forever")
                .hasSize(3);
        assertThat(real.size())
                .as("the real cache drains every extra on the next miss with candidates")
                .isEqualTo(2);
    }

    // ── Control 7: insertion order — bounded, evicts, drains, wrong victim ──────

    @Test
    void control7_insertion_order_evicts_the_project_the_agent_keeps_returning_to() {
        // Not in NC-001's original list, added because the plan gate showed the naive fixture
        // (bind A, bind B, bind C) is green under BOTH orderings. Re-reading A before binding C is
        // what separates them, so the separation deserves its own control.
        Map<Path, RetrievalService> insertionOrdered = new LinkedHashMap<>(); // no accessOrder
        BoundProjectServiceCache real = new BoundProjectServiceCache(2, root -> false, s -> { });

        for (Path root : List.of(A, B)) {
            insertionOrdered.put(abs(root), new RetrievalService());
            real.computeIfAbsent(root, key -> new RetrievalService());
        }
        insertionOrdered.get(abs(A)); // a hit — which an insertion-ordered map ignores
        real.computeIfAbsent(A, key -> new RetrievalService());

        Path victim = insertionOrdered.keySet().iterator().next();
        insertionOrdered.remove(victim);
        insertionOrdered.put(abs(C), new RetrievalService());
        real.computeIfAbsent(C, key -> new RetrievalService());

        assertThat(victim).as("FR-002 violated: it evicted the just-used project").isEqualTo(abs(A));
        assertThat(real.liveKeys())
                .as("the real cache keeps A, which was least recently USED last")
                .containsExactly(abs(A), abs(C));
    }
}
