package io.effective.retrieval.distribution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.mcp.McpToolGateway;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/**
 * Feature 368 — SC-008's four in-process arms, FR-007's propagation rule, the length-safe branch
 * predicate, and the two dispatch-throws cells.
 *
 * <p><b>All four arms drive a CLI dispatch that returns {@code 0}, and the asserted non-zero value is
 * {@code 3}.</b> Arms (1) and (2) differ ONLY in whether the opt-in is set; if the underlying invocation
 * returned {@code USAGE} = {@code 2} on its own, both arms would exit {@code 2} and the criterion could
 * not tell a working opt-in from an inert one — it would certify exactly the state FR-007 exists to
 * leave behind.
 *
 * <p>The opt-in is varied as an INJECTED STRING, never by mutating the process environment: this module
 * runs test classes concurrently, and a {@code System.getenv} inside the unit would make these arms
 * undrivable without mutating a shared environment.
 */
class LaunchDispatchOptInTest {

    private static final long FOUR_GIB = 4_294_967_296L;
    private static final long THREE_GIB = 3_221_225_472L;

    private final AtomicInteger gatewayCalls = new AtomicInteger();
    private final ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
    private final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
    private final PrintStream out = new PrintStream(outBytes, true, StandardCharsets.UTF_8);
    private final PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);

    private final Supplier<McpToolGateway> countingGateway = () -> {
        gatewayCalls.incrementAndGet();
        throw new AssertionError("the gateway supplier must never be invoked on the CLI branch");
    };

    /**
     * Drives the REAL {@code JavaRetrievalCli} dispatch — no seam, no stub. {@code diagnostics} needs no
     * index and no facade and returns {@code OK} = {@code 0} on its own, and an unrecognised token returns
     * {@code USAGE} = {@code 2}, so the arms below get their dispatch codes from the shipped command
     * surface rather than from an injected number that could drift from it.
     */
    private int runCli(VmOptionSource source, String optIn, String... args) {
        Supplier<RetrievalCliFacade> facade = () -> null;
        int code = LaunchDispatch.run(args, new ByteArrayInputStream(new byte[0]), out, err, source,
                JvmAdvisoryRenderer.standard(), optIn, countingGateway, facade);
        out.flush();
        err.flush();
        return code;
    }

    private String stderr() {
        return errBytes.toString(StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------------ SC-008 arms 1-4

    /** Arm (1) — opt-in set, launch (i)'s flag state, a dispatch that succeeds on its own. */
    @Test
    void theOptInTurnsAZeroExitIntoThreeOnAnUnflaggedJvm() {
        int code = runCli(StubVmOptionSource.withHeap(FOUR_GIB, "VM_CREATION").flagsOff(), "strict", "diagnostics");

        assertThat(code)
                .as("G1.1: 3, and one value however many conditions fired. 1 and 2 are already "
                        + "JavaRetrievalCli's FAILURE and USAGE, and reusing either would make an opt-in "
                        + "failure indistinguishable from a command failure in a CI log")
                .isEqualTo(3);
        assertThat(stderr()).contains("er.jvm.flag-absent");
    }

    /** Arm (2) — the SAME invocation without the opt-in exits zero. The only difference is the string. */
    @Test
    void withoutTheOptInTheSameViolationExitsZero() {
        int code = runCli(StubVmOptionSource.withHeap(FOUR_GIB, "VM_CREATION").flagsOff(), null, "diagnostics");

        assertThat(code).isZero();
        assertThat(stderr())
                .as("the advisory is still emitted — the opt-in changes the exit code and nothing else")
                .contains("er.jvm.flag-absent");
    }

    /** Arm (3) — the HEAP arm failing on its own, with both flags satisfied (sabotage v). */
    @Test
    void theHeapArmFailsTheBuildOnItsOwnWithNoFlagViolationPresent() {
        int code = runCli(StubVmOptionSource.withHeap(THREE_GIB, "VM_CREATION").flagsOn(), "strict", "diagnostics");

        assertThat(code).isEqualTo(3);
        assertThat(stderr())
                .contains("er.jvm.heap-below-advisory")
                .as("no flag is missing here, so a gate whose heap advisory is dead code fails HERE and "
                        + "nowhere else")
                .doesNotContain("er.jvm.flag-absent");
    }

    /** Arm (4) — both flags and a 4 GiB heap: the boundary case exits zero even under the opt-in. */
    @Test
    void aFullySatisfiedJvmExitsZeroEvenUnderTheOptIn() {
        int code = runCli(StubVmOptionSource.withHeap(FOUR_GIB, "VM_CREATION").flagsOn(), "strict", "diagnostics");

        assertThat(code).isZero();
        assertThat(stderr()).isEmpty();
    }

    /**
     * FR-007's propagation rule — the part an implementer gets wrong. The opt-in may turn a ZERO exit
     * into a non-zero one and nothing else; a non-zero code produced by the CLI itself is propagated
     * unchanged, or the gate masks real failures.
     */
    @Test
    void aRealCliFailureIsPropagatedUnchangedEvenWithAFailConditionLive() {
        int code = runCli(StubVmOptionSource.withHeap(THREE_GIB, "VM_CREATION").flagsOff(), "strict", "nonsense");

        assertThat(code)
                .as("2, never 3: the gate must never overwrite a command's own failure code")
                .isEqualTo(2);
    }

    /** FR-021.4 — an UNKNOWN never fails the CLI, not even under the opt-in. */
    @Test
    void anUnknownOnlyReadingNeverFailsTheCliUnderTheOptIn() {
        int code = runCli(new StubVmOptionSource().throwing(new IllegalStateException("no bean")),
                "strict", "diagnostics");

        assertThat(code)
                .as("an unknown is not a proven violation; failing on it would break CI on any JVM whose "
                        + "diagnostics ER cannot read")
                .isZero();
        assertThat(stderr()).contains("er.jvm.probe-unavailable");
    }

    /**
     * FR-021.4 in the shape the final review found (Important 1), and the arm that gives it teeth: an
     * unreadable {@code MaxHeapSize} used to reach {@code er.jvm.heap-below-advisory}, which
     * {@code failsUnderOptIn} keys on — so on a JVM whose diagnostics bean answers without carrying that
     * option name, EVERY {@code ER_JVM_GATE=strict} CLI launch exited 3, permanently, on a machine with
     * any amount of RAM. The gate cell above proves the diagnostic is gone; this proves the exit code is.
     */
    @Test
    void anUnreadableHeapNeverFailsTheCliUnderTheOptIn() {
        int code = runCli(StubVmOptionSource.withHeap(FOUR_GIB, "VM_CREATION").flagsOn()
                .absent(JvmMemoryGate.OPTION_MAX_HEAP_SIZE), "strict", "diagnostics");

        assertThat(code)
                .as("G7: an option ER could not read is not a proven violation and never fails the opt-in")
                .isZero();
        assertThat(stderr())
                .contains("er.jvm.probe-unavailable")
                .doesNotContain("er.jvm.heap-below-advisory")
                .doesNotContain("-1 bytes");
    }

    /** G1 — the length-safe predicate. A bare {@code args[0].equals("serve")} throws here. */
    @Test
    void aNoArgumentInvocationReachesTheCliUsagePathInsteadOfThrowing() {
        int code = runCli(StubVmOptionSource.withHeap(FOUR_GIB, "VM_CREATION").flagsOn(), null);

        assertThat(code).as("today's behaviour: JavaRetrievalCli prints usage and returns USAGE = 2")
                .isEqualTo(2);
        assertThat(outBytes.size()).as("and stdout stays empty").isZero();
    }

    /** FR-004 — the gateway supplier is never invoked on the CLI branch. Asserted, not assumed. */
    @Test
    void theGatewaySupplierIsNeverInvokedOnTheCliBranch() {
        runCli(StubVmOptionSource.withHeap(FOUR_GIB, "VM_CREATION").flagsOn(), null, "diagnostics");

        assertThat(gatewayCalls.get())
                .as("defaultGateway() builds a RetrievalRuntimeFactory and reads ER_MCP_TOOL_TIER, so an "
                        + "eager get() would do both on EVERY CLI invocation that never uses a gateway")
                .isZero();
    }

    // ------------------------------------------------------------------ FR-021.1 — the net's SCOPE

    /**
     * The only executable check that FR-021.1's {@code catch (Throwable)} wraps evaluate + render ONLY.
     * A run-wide catch around the whole of {@code run} would swallow whatever the dispatch throws, record
     * it as an UNKNOWN probe result and return a success code — changing today's exception behaviour on
     * both dispatch paths (FR-019), with no other criterion in this feature able to see it.
     *
     * <p>The SUPPLIER is the seam, not a throwing facade: {@code JavaRetrievalCli.execute} catches
     * {@code RuntimeException} itself, so a throwing facade would never reach the net and could not tell
     * a scoped catch from a run-wide one.
     */
    @Test
    void aThrowingCliDispatchPropagatesInsteadOfBecomingAnUnknownProbe() {
        Supplier<RetrievalCliFacade> exploding = () -> {
            throw new IllegalStateException("dispatch blew up");
        };
        assertThatThrownBy(() -> LaunchDispatch.run(new String[] {"diagnostics"},
                new ByteArrayInputStream(new byte[0]), out, err,
                StubVmOptionSource.withHeap(FOUR_GIB, "VM_CREATION").flagsOff(),
                JvmAdvisoryRenderer.standard(), "strict", countingGateway, exploding))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("dispatch blew up");
        err.flush();
        assertThat(stderr()).doesNotContain("er.jvm.probe-unavailable");
    }

    /** The same, on the serve branch — the net must not wrap {@code McpServerMain.serve} either. */
    @Test
    void aThrowingServeDispatchPropagatesInsteadOfBecomingAnUnknownProbe() {
        Supplier<McpToolGateway> exploding = () -> {
            throw new IllegalStateException("gateway blew up");
        };
        assertThatThrownBy(() -> LaunchDispatch.run(new String[] {"serve"},
                new ByteArrayInputStream(new byte[0]), out, err,
                StubVmOptionSource.withHeap(FOUR_GIB, "VM_CREATION").flagsOff(),
                JvmAdvisoryRenderer.standard(), null, exploding, () -> null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("gateway blew up");
        err.flush();
        assertThat(stderr()).doesNotContain("er.jvm.probe-unavailable");
    }
}
