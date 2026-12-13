package io.effective.retrieval.mcp;

import io.effective.retrieval.core.api.model.RetrievalStatus;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Set;

/**
 * Feature 358 (ROADMAP #222, FR-004/FR-004a/FR-004b) — the single shared release for asynchronous
 * index work started against a {@code @TempDir}.
 *
 * <p><b>Why this exists.</b> MCP indexing is asynchronous by design (feature 035, a
 * do-not-re-litigate decision): {@code AsyncIndexingCoordinator.submit} hands the job to a daemon
 * pool and returns. A test that treats it as synchronous returns while the job is still writing
 * {@code <root>/.effective-retrieval}, and JUnit then deletes that {@code @TempDir} underneath the
 * writer. The result is {@code Failed to close extension context} →
 * {@code DirectoryNotEmptyException} — a teardown error, never a failed assertion, and routinely
 * reported against an unrelated test class. That combination is why it survived undiagnosed.
 *
 * <p><b>Why awaiting, not cancelling.</b> {@code AsyncIndexingCoordinator.close()} calls
 * {@code shutdownNow()}, which interrupts without waiting. An interrupted job can still finish a
 * write and re-create {@code .effective-retrieval} after the interrupt returns, so cancellation alone
 * does not make the directory safe to delete.
 *
 * <p><b>Why it lives in {@code retrieval-mcp}.</b> There are two ways to start async index work — the
 * facade ({@code McpRetrievalFacade.indexProject}) and the gateway
 * ({@code manage_project_index/reindex}) — and both populations need releasing. This module is the
 * one that can see both types, so it publishes a test-jar and {@code retrieval-tests} consumes it.
 * FR-004b wants one shared release rather than another private copy; eleven private
 * {@code awaitTerminal}/{@code awaitBound}/{@code awaitSucceeded} helper declarations already exist
 * here (an early count said nine).
 *
 * <p>Note the existing private copies return quietly when their attempt budget runs out. This one
 * <b>fails</b>: a silent timeout is the same false green in a different costume.
 */
public final class AsyncIndexReleaseFixture {

    /**
     * Terminal job states, exactly as FR-001 defines them.
     *
     * <p>{@code NOT_INDEXED} and {@code INCOMPATIBLE} are deliberately excluded — but NOT for the
     * reason an earlier version of this comment gave. That version claimed a window between
     * {@code submit} returning and the coordinator publishing the job. There is no such window:
     * {@code AsyncIndexingCoordinator.submit} is {@code synchronized} and does
     * {@code running.put(...)} and {@code store.save(...)} <em>before</em> {@code executor.submit},
     * and {@code status()} is {@code synchronized} and reads {@code running} first. The claim was
     * wrong and is corrected here rather than quietly deleted.
     *
     * <p>The real hazard is the opposite one, and it is why {@link #awaitTerminal(McpRetrievalFacade,
     * Path, String)} exists: see that method.
     */
    private static final Set<String> TERMINAL = Set.of("SUCCEEDED", "REUSED", "FAILED");

    /** FR-004a: production default, well below the 900s surefire fork timeout. */
    static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(60);

    private static final Duration POLL_INTERVAL = Duration.ofMillis(25);

    private AsyncIndexReleaseFixture() {
    }

    /**
     * Facade form. Blocks until async index work against {@code projectRoot} is terminal, so the
     * directory is safe for JUnit to delete. A no-op when the job is already terminal.
     *
     * @throws AssertionError if no terminal state is reached within {@link #DEFAULT_TIMEOUT}
     */
    public static RetrievalStatus awaitTerminal(McpRetrievalFacade facade, Path projectRoot) {
        return awaitTerminal(facade, projectRoot, (String) null);
    }

    /**
     * Await the job identified by {@code expectedJobId} — the id returned by the {@code indexProject}
     * call being released. <b>Prefer this form.</b>
     *
     * <p>Without a job id this fixture can be fooled into returning instantly.
     * {@code McpRetrievalFacade.indexStatus(root)} falls back to {@code manifestDerivedStatus} when
     * its own coordinator has no job for that root, and {@code ManifestStatusReader} hard-codes
     * {@code state = "SUCCEEDED"} from <em>mere manifest presence</em> — its own comment says so. So
     * a second facade over a root another coordinator is still indexing reads {@code SUCCEEDED} at
     * once and releases nothing. Pinning the job id makes the wait be about the job that was
     * actually submitted.
     */
    public static RetrievalStatus awaitTerminal(McpRetrievalFacade facade, Path projectRoot,
            String expectedJobId) {
        return awaitTerminal(facade, projectRoot, DEFAULT_TIMEOUT, expectedJobId);
    }

    /** Timeout-injectable facade form, so the expiry path can be tested in milliseconds. */
    static RetrievalStatus awaitTerminal(McpRetrievalFacade facade, Path projectRoot,
            Duration timeout) {
        return awaitTerminal(facade, projectRoot, timeout, null);
    }

    static RetrievalStatus awaitTerminal(McpRetrievalFacade facade, Path projectRoot,
            Duration timeout, String expectedJobId) {
        // The terminal status is captured by the probe itself rather than re-read afterwards: a
        // second call would double the cost of the common already-terminal case for no information.
        java.util.concurrent.atomic.AtomicReference<RetrievalStatus> seen = new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicReference<String> observed = new java.util.concurrent.atomic.AtomicReference<>();
        poll(observed, () -> {
            RetrievalStatus s = facade.indexStatus(projectRoot);
            seen.set(s);
            if (s == null) {
                return null;
            }
            // A status for a DIFFERENT job (or a manifest-derived one carrying no job id at all)
            // says nothing about the job we are waiting on.
            if (expectedJobId != null && !expectedJobId.equals(s.jobId())) {
                // Not terminal for OUR job — but a state WAS observed, and FR-004a wants the
                // diagnostic to name it. Returning null here made the timeout message read
                // "last observed state was <none>" on the pinned path, which is the path the
                // parity tests use, i.e. the one where the message would matter.
                observed.set("state=" + s.state() + " (job " + s.jobId() + ", not the awaited "
                        + expectedJobId + ")");
                return null;
            }
            observed.set(String.valueOf(s.state()));
            return s.state();
        }, projectRoot, timeout);
        return seen.get();
    }

    /**
     * Gateway form, for tests that drive {@code manage_project_index} rather than holding a facade.
     * The gateway builds the same {@link AsyncIndexingCoordinator} underneath, so it races the same
     * way — this population was missed by a first pass that looked only for facade calls.
     */
    // NOTE: the gateway form has no job-id pinning. Its probe goes through the same
    // facade.indexStatus(Path) -> manifestDerivedStatus path whose hard-coded "SUCCEEDED" motivated
    // pinning on the facade form, so where TWO gateways share one root (McpStoredIndexRestartTest is
    // exactly that shape) it can observe the other coordinator's completion. Adequate where the
    // gateway that submitted is the gateway awaited, which is every current caller.
    public static void awaitTerminal(McpToolGateway gateway, Path projectRoot) {
        awaitTerminal(gateway, projectRoot, DEFAULT_TIMEOUT);
    }

    @SuppressWarnings("unchecked")
    static void awaitTerminal(McpToolGateway gateway, Path projectRoot, Duration timeout) {
        poll(new java.util.concurrent.atomic.AtomicReference<>(), () -> {
            Object raw = gateway.invoke("manage_project_index",
                    Map.of("action", "inspect", "projectRoot", projectRoot.toString()));
            if (!(raw instanceof Map<?, ?> map)) {
                return null;
            }
            Object state = ((Map<String, Object>) map).get("state");
            return state == null ? null : String.valueOf(state);
        }, projectRoot, timeout);
    }

    private static void poll(java.util.concurrent.atomic.AtomicReference<String> observed,
            StateReader reader, Path projectRoot, Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        String last = null;
        while (true) {
            last = reader.read();
            if (last != null && TERMINAL.contains(last)) {
                return;
            }
            if (System.nanoTime() >= deadline) {
                // FR-004a: name the root AND the last observed state. A bare "timed out" would send
                // the next reader back to the guesswork this feature exists to end.
                throw new AssertionError("Async index work against " + projectRoot
                        + " did not reach a terminal state within " + timeout
                        + "; last observed state was "
                        + (last != null ? last : observed.get() != null ? observed.get() : "<none>")
                        + ". The @TempDir cannot be deleted safely while a job is still writing to it.");
            }
            try {
                Thread.sleep(POLL_INTERVAL.toMillis());
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Interrupted while releasing async index work against "
                        + projectRoot, ex);
            }
        }
    }

    @FunctionalInterface
    private interface StateReader {
        String read();
    }
}
