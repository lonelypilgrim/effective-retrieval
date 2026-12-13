package io.effective.retrieval.mcp.trace;

import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.McpToolGateway;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T020, T021, T022, T023, T025 — the census emitted at the status-observation ATTEMPT site, driven
 * through the real {@code McpServerMain.serve} loop.
 *
 * <p><strong>Every assertion here is over the line that reached DISK.</strong> A test that asserted
 * the three production branches would pass while {@code unavailable} still landed as an absence in
 * the file, and it would stay that way until the reader was written.
 *
 * <p><strong>The site is {@code McpServerMain.initializeResult}, not the gateway.</strong> The plan
 * pinned emission to {@code McpToolGateway.statusOrNull()}; feature 370's {@code TraceLayeringTest}
 * forbids a capture point in that class, because it is shared with the CLI. The immediate CALLER of
 * {@code statusOrNull} sees the attempt's own outcome exactly — a status naming a generation, a
 * status naming none, or {@code null} for absent-threw-or-null — so FR-003a is satisfied without
 * amending a committed architectural guard. What FR-003a forbids is the CACHE
 * ({@code cachedStatusOrNull}), which {@code statusOrNull} leaves untouched on a failed attempt.
 */
class CensusAttemptSiteTest {

    private static final String INITIALIZE =
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{}}";

    /** A gateway whose status supplier counts its invocations. */
    private static McpToolGateway gatewayWith(Supplier<RetrievalStatus> supplier, AtomicInteger probes) {
        McpToolGateway gateway = TraceServerFixture.gateway();
        gateway.installStatusSupplier(() -> {
            probes.incrementAndGet();
            return supplier.get();
        });
        return gateway;
    }

    private static Optional<JsonNode> censusLine(TraceServerFixture.Run run) throws IOException {
        List<JsonNode> found = new ArrayList<>();
        List<String> lines = run.recordLines();
        for (int i = 1; i < lines.size(); i++) {
            JsonNode node = ResponseJson.mapper().readTree(lines.get(i));
            if (TraceCensusLine.KIND.equals(node.path("kind").asText())) {
                found.add(node);
            }
        }
        assertThat(found).as("at most one census line per record (FR-002)").hasSizeLessThan(2);
        return found.isEmpty() ? Optional.empty() : Optional.of(found.get(0));
    }

    // --- T020: all three attempt outcomes, as WRITTEN lines --------------------------------------

    @Test
    void aSupplierReturningABoundStatusWritesOneBoundCensus(@TempDir Path dir) throws Exception {
        AtomicInteger probes = new AtomicInteger();
        TraceServerFixture.Run run = TraceServerFixture.run(dir,
                new TraceServerFixture.SteppingClock(1L, 1L),
                gatewayWith(() -> CensusFixtures.bound("generation-a", 41032, 128773), probes),
                INITIALIZE);

        JsonNode census = censusLine(run).orElseThrow();
        assertThat(census.path("state").asText()).isEqualTo(TraceCensusLine.STATE_BOUND);
        assertThat(census.path("generationId").asText()).isEqualTo("generation-a");
        assertThat(census.path("artifactCount").asInt()).isEqualTo(41032);
        assertThat(census.path("linkCount").asInt()).isEqualTo(128773);
    }

    @Test
    void aSupplierReturningNoGenerationWritesOneUnboundCensusWithExplicitNulls(@TempDir Path dir)
            throws Exception {
        TraceServerFixture.Run run = TraceServerFixture.run(dir,
                new TraceServerFixture.SteppingClock(1L, 1L),
                gatewayWith(CensusFixtures::unbound, new AtomicInteger()), INITIALIZE);

        JsonNode census = censusLine(run).orElseThrow();
        assertThat(census.path("state").asText()).isEqualTo(TraceCensusLine.STATE_UNBOUND);
        assertThat(census.path("generationId").isNull()).isTrue();
        assertThat(census.path("artifactCount").isNull()).isTrue();
        assertThat(census.path("linkCount").isNull()).isTrue();
    }

    @Test
    void aThrowingSupplierWritesOneUnavailableCensusAndNotAnAbsence(@TempDir Path dir) throws Exception {
        // THE finding FR-003a exists for. statusOrNull returns null for a throwing supplier and
        // does NOT update the status cache, so a cache-derived census could not tell this apart
        // from a session in which no attempt happened at all.
        TraceServerFixture.Run run = TraceServerFixture.run(dir,
                new TraceServerFixture.SteppingClock(1L, 1L),
                gatewayWith(() -> {
                    throw new IllegalStateException("the index status could not be read");
                }, new AtomicInteger()), INITIALIZE);

        JsonNode census = censusLine(run).orElseThrow();
        assertThat(census.path("state").asText()).isEqualTo(TraceCensusLine.STATE_UNAVAILABLE);
        assertThat(census.path("generationId").isNull()).isTrue();
    }

    @Test
    void aSupplierReturningNullWritesOneUnavailableCensus(@TempDir Path dir) throws Exception {
        TraceServerFixture.Run run = TraceServerFixture.run(dir,
                new TraceServerFixture.SteppingClock(1L, 1L),
                gatewayWith(() -> null, new AtomicInteger()), INITIALIZE);
        assertThat(censusLine(run).orElseThrow().path("state").asText())
                .isEqualTo(TraceCensusLine.STATE_UNAVAILABLE);
    }

    @Test
    void anAbsentSupplierWritesOneUnavailableCensus(@TempDir Path dir) throws Exception {
        // No supplier installed at all -- still an ATTEMPT, and its outcome is `unavailable`.
        // A BARE gateway, deliberately: TraceServerFixture.gateway() installs the production
        // supplier, so it answers `unbound`, which is a different fact and a different state.
        TraceServerFixture.Run run = TraceServerFixture.run(dir,
                new TraceServerFixture.SteppingClock(1L, 1L),
                new McpToolGateway(), INITIALIZE);
        assertThat(censusLine(run).orElseThrow().path("state").asText())
                .isEqualTo(TraceCensusLine.STATE_UNAVAILABLE);
    }

    @Test
    void aSessionWithNoStatusObservationAttemptWritesNoCensusLineAtAll(@TempDir Path dir)
            throws Exception {
        // FR-012, the FOURTH fact. No `initialize` frame means no attempt, and an absence is the
        // ONLY way a record has no census.
        TraceServerFixture.Run run = TraceServerFixture.run(dir,
                new TraceServerFixture.SteppingClock(1L, 1L),
                gatewayWith(() -> CensusFixtures.bound("generation-a", 1, 1), new AtomicInteger()),
                TraceServerFixture.call(2, "get_tool_docs", "{}"));

        assertThat(censusLine(run)).isEmpty();
        assertThat(run.entries()).as("the session did happen; only the attempt did not").hasSize(1);
    }

    // --- T021: the once-token, and it is spent on the ATTEMPT -------------------------------------

    @Test
    void twoStatusObservationAttemptsInOneSessionWriteOneCensus(@TempDir Path dir) throws Exception {
        TraceServerFixture.Run run = TraceServerFixture.run(dir,
                new TraceServerFixture.SteppingClock(1L, 1L),
                gatewayWith(new Supplier<>() {
                    private int calls;

                    @Override
                    public RetrievalStatus get() {
                        return CensusFixtures.bound("generation-" + (++calls), calls, calls);
                    }
                }, new AtomicInteger()),
                INITIALIZE,
                "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"initialize\",\"params\":{}}");

        JsonNode census = censusLine(run).orElseThrow();
        assertThat(census.path("generationId").asText())
                .as("the FIRST attempt's outcome, never a later one's")
                .isEqualTo("generation-1");
    }

    // --- C6's call-site leg: the attempt's object, never the cache --------------------------------

    @Test
    void aFailedAttemptAfterASuccessfulOneIsUnavailableAndNotTheStaleCachedGeneration(
            @TempDir Path dir) throws Exception {
        // C6's CALL-SITE leg, and the only shape in which the cache-vs-attempt distinction is
        // observable at all.
        //
        // A first draft of this test primed the cache and then let the attempt SUCCEED. It could
        // not fail: statusOrNull assigns `lastObservedStatus = computed` before emitting, so on a
        // successful attempt the cache and the attempt's own object are the SAME reference, and a
        // census built from either is identical. Replacing `attempted` with `lastObservedStatus`
        // in the production code left that draft green -- a guard that cannot distinguish the
        // defect from the fix.
        //
        // The distinction only exists when the attempt FAILS: statusOrNull returns null and does
        // NOT update the cache, so a cache-derived census would publish the PREVIOUS attempt's
        // generation and counts as though they had just been observed -- reporting a healthy bound
        // index for a session in which the status could not be read at all.
        McpToolGateway gateway = gatewayWith(new Supplier<>() {
            private int calls;

            @Override
            public RetrievalStatus get() {
                if (++calls == 1) {
                    return CensusFixtures.bound("generation-stale", 41032, 128773);
                }
                throw new IllegalStateException("the index status could not be read");
            }
        }, new AtomicInteger());
        gateway.statusOrNull(); // primes lastObservedStatus; no recorder installed yet

        TraceServerFixture.Run run = TraceServerFixture.run(dir,
                new TraceServerFixture.SteppingClock(1L, 1L), gateway, INITIALIZE);

        JsonNode census = censusLine(run).orElseThrow();
        assertThat(census.path("state").asText())
                .as("the attempt's OWN outcome, never the last one that happened to work")
                .isEqualTo(TraceCensusLine.STATE_UNAVAILABLE);
        assertThat(census.path("generationId").isNull()).isTrue();
        assertThat(census.path("artifactCount").isNull()).isTrue();
    }

    // --- T022 / T023: the census is FREE, and the disabled path does nothing ----------------------

    @Test
    void theCensusInvokesTheStatusSupplierZeroAdditionalTimes(@TempDir Path dir) throws Exception {
        // Guard C5 as a CONJUNCTION. "Zero probes" is a guard whose passing state is *nothing
        // happened*, which is exactly the shape that passes when the instrument is disconnected --
        // so this also asserts the supplier was installed and that initialize invoked it once.
        AtomicInteger probes = new AtomicInteger();
        McpToolGateway gateway =
                gatewayWith(() -> CensusFixtures.bound("generation-a", 41032, 128773), probes);

        TraceServerFixture.Run run = TraceServerFixture.run(dir,
                new TraceServerFixture.SteppingClock(1L, 1L), gateway, INITIALIZE,
                TraceServerFixture.call(2, "get_tool_docs", "{}"),
                TraceServerFixture.call(3, "get_tool_docs", "{}"));

        assertThat(censusLine(run)).as("the census was actually taken").isPresent();
        assertThat(probes.get())
                .as("the supplier is installed and initialize invokes it EXACTLY once; the census "
                        + "adds zero further invocations")
                .isEqualTo(1);
        assertThat(run.entries()).hasSize(2);
    }

    @Test
    void aZeroProbeCountIsReachableByDISCONNECTIONWhichIsWhyTheGuardPinsExactlyOne() {
        // What this establishes, stated precisely rather than dressed up as a guard: `0` is a
        // REACHABLE invocation count, produced by an instrument that was never wired. That is why
        // C5 pins the count to EXACTLY 1 rather than asserting "no growth" -- an assertion of the
        // form `probes >= 0`, or a fixture that installs nothing, would pass on a disconnected
        // instrument. It cannot itself go red on a census defect, and it is not counted as one of
        // C5's legs; C5's legs are in the test above.
        AtomicInteger probes = new AtomicInteger();
        McpToolGateway gateway = new McpToolGateway();
        gateway.statusOrNull();
        assertThat(probes.get())
                .as("a zero here is the DISCONNECTED case, not the free-census case")
                .isZero();
    }

    @Test
    void withTracingOffTheSupplierIsStillInvokedOnceAndNoClockIsRead() {
        // US3.2 / feature 370 FR-008. The emission site sits on the ALWAYS-ON status path, so the
        // gate must be checked before the clock is read and before anything is constructed. The
        // ATTEMPT itself is unchanged -- the status observation is the server's, not the census's.
        AtomicInteger probes = new AtomicInteger();
        McpToolGateway gateway =
                gatewayWith(() -> CensusFixtures.bound("generation-a", 41032, 128773), probes);

        TraceServerFixture.Run run = TraceServerFixture.run(null,
                new TraceServerFixture.ForbiddenClock(), gateway, INITIALIZE);

        assertThat(probes.get()).isEqualTo(1);
        assertThat(run.traceDirectory()).isNull();
        assertThat(run.stderr()).doesNotContain("[trace]");
    }

    // --- T045 / SC-014: the PAIRED run, both halves in one test ---------------------------------

    @Test
    void aFailedFirstAttemptEmitsOneUnavailableLineAndASessionThatNeverAttemptsEmitsNone(
            @TempDir Path root) throws Exception {
        // SC-014 as ONE measurement rather than two tests that happen to agree. Two sessions, the
        // SAME gateway configuration, differing only in whether an `initialize` frame arrives:
        //   * the attempt FAILS  -> exactly one line, `state: "unavailable"`;
        //   * no attempt is made -> NO line;
        // and the supplier-invocation count matches the pre-census baseline in both, so neither
        // outcome was bought with a probe.
        AtomicInteger failedProbes = new AtomicInteger();
        TraceServerFixture.Run failed = TraceServerFixture.run(root.resolve("failed"),
                new TraceServerFixture.SteppingClock(1L, 1L),
                gatewayWith(() -> {
                    throw new IllegalStateException("the index status could not be read");
                }, failedProbes), INITIALIZE);

        AtomicInteger neverProbes = new AtomicInteger();
        TraceServerFixture.Run never = TraceServerFixture.run(root.resolve("never"),
                new TraceServerFixture.SteppingClock(1L, 1L),
                gatewayWith(() -> {
                    throw new IllegalStateException("the index status could not be read");
                }, neverProbes), TraceServerFixture.call(2, "get_tool_docs", "{}"));

        assertThat(censusLine(failed).orElseThrow().path("state").asText())
                .isEqualTo(TraceCensusLine.STATE_UNAVAILABLE);
        assertThat(censusLine(never))
                .as("no attempt was made, and an ABSENT line is the only way a record has no census")
                .isEmpty();

        // The two are not the same fact rendered twice: the reader separates them.
        TraceSummariser summariser = new TraceSummariser(TraceConfigResources.load());
        TraceSummariser.SessionCensus failedCensus =
                summariser.summarise(root.resolve("failed")).censuses().get(0);
        TraceSummariser.SessionCensus neverCensus =
                summariser.summarise(root.resolve("never")).censuses().get(0);
        assertThat(failedCensus.present()).isTrue();
        assertThat(neverCensus.present()).isFalse();

        // The baseline: `initialize` invokes the supplier once and only once; a session with no
        // `initialize` invokes it not at all. Neither number contains a census probe.
        assertThat(failedProbes.get()).isEqualTo(1);
        assertThat(neverProbes.get()).isZero();
        assertThat(never.entries()).as("the session ran; only the attempt did not").hasSize(1);
    }

    // --- T025 / guard C3: the four outcomes are pairwise distinct ---------------------------------

    @Test
    void theFourOutcomesArePairwiseDistinct(@TempDir Path root) throws Exception {
        record Case(String name, Supplier<RetrievalStatus> supplier, boolean attempt) {
        }
        List<Case> cases = List.of(
                new Case("bound", () -> CensusFixtures.bound("generation-a", 41032, 128773), true),
                new Case("unbound", CensusFixtures::unbound, true),
                new Case("unavailable", () -> {
                    throw new IllegalStateException("no");
                }, true),
                new Case("no-attempt", () -> CensusFixtures.bound("generation-a", 1, 1), false));

        Set<String> readings = new LinkedHashSet<>();
        for (Case one : cases) {
            Path dir = root.resolve(one.name());
            TraceServerFixture.Run run = TraceServerFixture.run(dir,
                    new TraceServerFixture.SteppingClock(1L, 1L),
                    gatewayWith(one.supplier(), new AtomicInteger()),
                    one.attempt() ? INITIALIZE : TraceServerFixture.call(2, "get_tool_docs", "{}"));

            TraceSummariser.Summary summary =
                    new TraceSummariser(TraceConfigResources.load()).summarise(dir);
            TraceSummariser.SessionCensus census = summary.censuses().get(0);
            readings.add(census.line() == null
                    // The fourth outcome is an ABSENCE and is represented outside the classifier.
                    ? "no census taken"
                    : CensusReading.of(census.line()).toString());
        }

        assertThat(readings)
                .as("bound, unbound, unavailable and no-census must be four different readings")
                .hasSize(4);
    }
}
