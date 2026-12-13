package io.effective.retrieval.mcp;

import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Feature 358 (P6/P7) — the two ends of {@link AsyncIndexReleaseFixture}'s contract.
 *
 * <p>Both tests drive a stubbed {@link McpRetrievalFacade} rather than a real index. That is
 * deliberate: the properties under test are "returns immediately when already terminal" and "fails
 * with a useful diagnostic when it never does", and neither can be observed deterministically
 * against a real indexer whose completion time is exactly the thing that varies.
 */
class AsyncIndexReleaseFixtureTest {

    @TempDir
    Path projectRoot;

    /** A facade whose {@code indexStatus} always reports the given state. */
    private static final class StubFacade extends McpRetrievalFacade {
        private final String state;
        private final AtomicInteger statusReads = new AtomicInteger();

        StubFacade(String state) {
            super(new RetrievalService());
            this.state = state;
        }

        @Override
        public RetrievalStatus indexStatus(Path root) {
            statusReads.incrementAndGet();
            return new RetrievalStatus(null, null, "FRESH", List.of(), state,
                    root.toString(), "index-job-stub", null, null, null, null, null, null, null, null);
        }
    }

    @Test
    void anAlreadyTerminalJobIsReleasedImmediatelyRatherThanSlept() {
        StubFacade facade = new StubFacade("SUCCEEDED");

        long startedAt = System.nanoTime();
        RetrievalStatus released = AsyncIndexReleaseFixture.awaitTerminal(facade, projectRoot);
        Duration elapsed = Duration.ofNanos(System.nanoTime() - startedAt);

        assertThat(released.state()).isEqualTo("SUCCEEDED");
        // The point of the bound: "did not throw" would pass just as happily against a fixed sleep,
        // which is the implementation FR-004 forbids. One status read and out.
        assertThat(elapsed).as("an already-terminal job must cost one status read, not a delay")
                .isLessThan(Duration.ofMillis(250));
        assertThat(facade.statusReads.get()).isEqualTo(1);
    }

    @Test
    void aJobThatNeverTerminatesFailsWithTheRootAndTheLastObservedState() {
        StubFacade facade = new StubFacade("RUNNING");

        assertThatThrownBy(() ->
                AsyncIndexReleaseFixture.awaitTerminal(facade, projectRoot, Duration.ofMillis(120)))
                .isInstanceOf(AssertionError.class)
                // FR-004a: both facts must be in the message. A bare "timed out" sends the next
                // reader back to the guesswork this feature exists to end.
                .hasMessageContaining(projectRoot.toString())
                .hasMessageContaining("RUNNING");
    }

    /**
     * The GATEWAY form has its own probe — it reads {@code state} out of the {@code Map} that
     * {@code invoke} returns, not out of a {@link RetrievalStatus}. The diff gate flagged that the
     * facade tests above prove nothing about it, and it was right: a probe that never finds the key
     * would poll to the full timeout instead of releasing, turning the fix inert.
     */
    @Test
    void theGatewayFormReadsStateFromTheInvokeMapAndReleasesOnATerminalOne() {
        McpToolGateway gateway = gatewayReporting("SUCCEEDED");

        long startedAt = System.nanoTime();
        AsyncIndexReleaseFixture.awaitTerminal(gateway, projectRoot, Duration.ofSeconds(5));

        assertThat(Duration.ofNanos(System.nanoTime() - startedAt))
                .as("a terminal gateway state must release at once, not poll to the timeout")
                .isLessThan(Duration.ofMillis(250));
    }

    @Test
    void theGatewayFormTimesOutNamingTheRootAndTheLastObservedState() {
        McpToolGateway gateway = gatewayReporting("RUNNING");

        assertThatThrownBy(() ->
                AsyncIndexReleaseFixture.awaitTerminal(gateway, projectRoot, Duration.ofMillis(120)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(projectRoot.toString())
                .hasMessageContaining("RUNNING");
    }

    /**
     * The stub tests above prove the probe works against a handler we wrote. They do NOT prove it
     * works against the gateway the fixed tests actually use, and the diff gate was right to keep
     * pressing on that: if {@code McpServerMain.gatewayForTier}'s manage_project_index returned, say,
     * a Jackson {@code JsonNode} instead of a {@code Map}, the probe would read {@code null} forever,
     * poll to the full timeout, and the release would be inert while every stub test stayed green.
     *
     * <p>So assert the contract the probe depends on, directly on the real gateway. Only
     * {@code inspect} is called — no job is submitted, so this test starts nothing it must release.
     */
    @Test
    void theRealGatewayReturnsAMapCarryingStateWhichIsWhatTheProbeReads() {
        McpToolGateway real = McpServerMain.gatewayForTier(true);

        Object raw = real.invoke("manage_project_index",
                Map.of("action", "inspect", "projectRoot", projectRoot.toString()));

        assertThat(raw)
                .as("the gateway probe casts to Map; a different shape would make the release inert")
                .isInstanceOf(Map.class);
        @SuppressWarnings("unchecked")
        Map<String, Object> payload = (Map<String, Object>) raw;
        assertThat(payload)
                .as("and reads the top-level 'state' key")
                .containsKey("state");
    }

    /**
     * The manifest-derived trap. {@code ManifestStatusReader} hard-codes {@code state="SUCCEEDED"}
     * from mere manifest presence, so a facade whose coordinator holds no job for a root still
     * reports SUCCEEDED — and an unpinned await would release instantly while another coordinator
     * is still writing. Pinning the job id must refuse that status.
     */
    @Test
    void aTerminalStatusForADifferentJobDoesNotRelease() {
        StubFacade facade = new StubFacade("SUCCEEDED");   // stub reports jobId "index-job-stub"

        assertThatThrownBy(() -> AsyncIndexReleaseFixture.awaitTerminal(
                facade, projectRoot, Duration.ofMillis(120), "index-job-THE-ONE-WE-SUBMITTED"))
                .as("a SUCCEEDED belonging to another job -- or to no job at all -- is not a release")
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(projectRoot.toString())
                // FR-004a on the PINNED path: the message must still name what was observed. The
                // branch that reports it had no oracle until this assertion existed, so it could
                // have regressed to "<none>" unnoticed -- which is what it used to print.
                .hasMessageContaining("not the awaited")
                .hasMessageContaining("SUCCEEDED");
    }

    /** A gateway whose manage_project_index handler always reports the given job state. */
    private static McpToolGateway gatewayReporting(String state) {
        McpToolGateway gateway = new McpToolGateway();
        gateway.register(new PluginToolDescriptor("manage_project_index", "stub", null, null,
                        1_000_000, "fast", List.of(), List.of(), "none", null),
                input -> Map.of("state", state));
        return gateway;
    }

    @Test
    void theProductionTimeoutStaysWellBelowTheSurefireForkTimeout() {
        // FR-004a. The fork timeout is 900s; an await that outlived it would surface as a killed
        // fork with no diagnostic instead of a failing test with one.
        assertThat(AsyncIndexReleaseFixture.DEFAULT_TIMEOUT).isLessThanOrEqualTo(Duration.ofSeconds(60));
    }
}
