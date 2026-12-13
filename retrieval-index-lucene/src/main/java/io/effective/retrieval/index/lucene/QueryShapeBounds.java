package io.effective.retrieval.index.lucene;

import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.IntPredicate;
import org.apache.lucene.search.IndexSearcher;

/**
 * Feature 385 (ROADMAP #278): the rules that stop a query-scaled clause expansion before the search
 * engine refuses it.
 *
 * <p>Rules only — no wire shape, no query construction. They live here rather than as more methods on
 * {@link LuceneArtifactSearch} because these are pure functions that can be exercised without an index, which is what makes the
 * per-site isolation tests possible at all. (An earlier version of this paragraph also claimed that
 * class is under a hot-class size ratchet. It is not — the pins cover {@code IndexingCoordinator},
 * {@code JavaRetrievalCli}, {@code McpServerMain} and {@code RetrievalService}. The split stands on
 * the testability reason alone.)
 *
 * <h2>Why the ceiling is read, never restated</h2>
 *
 * <p>{@link IndexSearcher#getMaxClauseCount()} is a JVM-wide setting a host can change. Measured at
 * its default of 1,024, a builder accepts 1,024 clauses and throws on the 1,025th — so a cap derived
 * from the live value is correct at any setting, while the literal 341 is correct at exactly one.
 *
 * <h2>What this class deliberately does not decide</h2>
 *
 * <p>{@link #capped} keeps a prefix of whatever list it is handed. It does <b>not</b> choose the
 * order. Each call site passes a list already in the order its contract names, and asserts that
 * order itself — a helper that also owned the ordering would re-import the set-iteration accident
 * the ordering requirement exists to forbid, and one helper test would then stand in for five
 * different call-site contracts.
 */
public final class QueryShapeBounds {

    /**
     * The text-scoring tier fans each issued token across three weighted fields, so its clause cost
     * is three per token. This constant is the arithmetic that turns the clause ceiling into a token
     * budget; it is not a tuning knob.
     */
    static final int CLAUSES_PER_ISSUED_TOKEN = 3;

    /**
     * Feature 385 (FR-012): the sabotage seam. A test disables one named bound and asserts that the
     * corresponding guard turns red.
     *
     * <p>{@link #disableForTest} <b>reports whether the request took effect</b>, and returns false for
     * a reason that is not a real bound code. That return value is the point: four sabotages on the
     * previous feature silently failed to apply and every one of them read as a passing test. A
     * sabotage that names a bound that does not exist must fail closed, not look like a guard holding.
     *
     * <p><b>Thread-confined, and that was found by a flaky test rather than by design.</b> The first
     * version was a {@code static volatile} field. Surefire runs test classes in parallel, so a
     * sabotage in one class switched a bound off underneath an unrelated class in another — a
     * feature-384 parity test failed once and passed on retry, which is the shape a shared mutable
     * static always eventually takes. A search runs synchronously on its caller's thread, so
     * confining the switch to that thread makes a sabotage visible to exactly the test that applied
     * it and to nothing else.
     */
    private static final ThreadLocal<Set<String>> DISABLED = ThreadLocal.withInitial(Set::of);

    private QueryShapeBounds() {
    }

    /** The live clause ceiling. Read per call: a host may set it, and a cached copy would go stale. */
    public static int clauseCeiling() {
        return IndexSearcher.getMaxClauseCount();
    }

    /**
     * The largest issued-token count whose fan-out fits under the ceiling — 341 at the default 1,024,
     * because 341 tokens produce 1,023 clauses and 342 produce 1,026.
     */
    public static int maxIssuedTokens() {
        return clauseCeiling() / CLAUSES_PER_ISSUED_TOKEN;
    }

    /**
     * The largest number of clauses one builder may still add, given how many it already holds.
     *
     * <p><b>Per builder, always.</b> The engine refuses per builder, so a cap that pooled a budget
     * across sites, or subtracted a parent builder's clauses, would be stricter than the engine's own
     * rule and would newly bound queries the engine accepts — the one thing this feature must not do.
     */
    public static int remainingClauseBudget(int clausesAlreadyAdded) {
        return Math.max(0, clauseCeiling() - clausesAlreadyAdded);
    }

    /**
     * The retained prefix of {@code units}, or {@code units} itself when it already fits.
     *
     * <p>Returns the same list instance when nothing is dropped, so a call site can tell "not
     * bounded" from "bounded to exactly its own size" by identity rather than by re-deriving the
     * comparison — and so no bound with {@code dropped == 0} is ever constructed.
     */
    public static <T> List<T> capped(List<T> units, int budget) {
        if (budget < 0) {
            throw new IllegalArgumentException("budget must not be negative: " + budget);
        }
        return units.size() <= budget ? units : List.copyOf(units.subList(0, budget));
    }

    /**
     * Feature 388 (ROADMAP #291, FR-002): the largest prefix length below {@code refused} that the
     * oracle accepts, or 0 when none is.
     *
     * <p>The oracle is the engine — a rewrite of the COMBINED query at that length — and it is asked,
     * never modelled: the engine inlines a tier's clauses beside the parent's filter clauses at rewrite,
     * and a construction-time count cannot see that (385's own flattened-count model was stricter than
     * the engine). {@code refused} is a length the caller has just seen refused; 0 is never asked,
     * because an empty prefix is not a query but a skipped tier.
     *
     * <p>Exponential step-down first ({@code refused−1, −2, −4, …}), then bisection between the last
     * refusal and the first acceptance. At the default ceiling the deficit is one or two tokens on the
     * text tier and at most seven units on the probe and content tiers, so the first or second probe
     * usually answers; the bisection bounds a caller who supplied dozens of required tokens at
     * {@code 2⌈log₂ d⌉ + 1} probes instead of {@code d}.
     */
    static int largestAccepted(int refused, IntPredicate accepted) {
        if (refused <= 1) {
            return 0;
        }
        int hi = refused; // known refused
        int lo = 0;       // the skipped-tier answer; never probed
        for (int step = 1; hi - step >= 1; step <<= 1) {
            int candidate = refused - step;
            if (candidate < 1) {
                break;
            }
            if (accepted.test(candidate)) {
                lo = candidate;
                break;
            }
            hi = candidate;
        }
        while (hi - lo > 1) {
            int mid = lo + (hi - lo) / 2;
            if (accepted.test(mid)) {
                lo = mid;
            } else {
                hi = mid;
            }
        }
        return lo;
    }

    /** Whether the named bound is currently active. Always true outside a sabotage test. */
    static boolean isEnabled(String reason) {
        return !DISABLED.get().contains(reason);
    }

    /**
     * Disable one bound for a sabotage test.
     *
     * @return true when the request took effect; false when {@code reason} is not a real bound code,
     *         so a mistyped sabotage fails closed instead of reading as a guard that held.
     */
    static boolean disableForTest(String reason) {
        if (!SearchDiagnosticCodes.QUERY_BOUND_CODES.contains(reason)) {
            return false;
        }
        // ACCUMULATES. An earlier version replaced the set, so a test disabling every bound in a loop
        // ended up with only the last one off — and the anti-vacuity control that loops them all was
        // silently asserting one bound rather than none. Found by the diff gate, not by the test.
        Set<String> next = new LinkedHashSet<>(DISABLED.get());
        next.add(reason);
        DISABLED.set(Set.copyOf(next));
        return DISABLED.get().contains(reason);
    }

    /** Restore every bound on this thread. Sabotage tests must call this even when they fail. */
    static void enableAllForTest() {
        DISABLED.remove();
    }
}
