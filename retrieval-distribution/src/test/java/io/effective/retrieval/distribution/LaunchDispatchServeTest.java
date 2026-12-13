package io.effective.retrieval.distribution;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.mcp.McpServerMain;
import io.effective.retrieval.mcp.McpToolGateway;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;

/**
 * Feature 368 — SC-006(a), SC-007, SC-013 and User Story 3, in process, through the PRODUCTION call site.
 *
 * <p><b>This class carries folded Critical (a), and it is the one most likely to be quietly undone.</b>
 * Both arms are driven with {@code System.setOut} / {@code System.setErr} installed to the SAME
 * {@link PrintStream} objects passed in as {@code out} / {@code err}, restored in a {@code finally}. In
 * production those aliases hold — {@code EffectiveRetrievalMain.main} supplies exactly
 * {@code System.out} / {@code System.err} — so this is the harness matching reality, not inventing a
 * condition. A harness capturing only the INJECTED streams cannot see an unconditional
 * {@code System.out.write} at all: it lands in no {@code ByteArrayOutputStream} the harness reads, and on
 * the process-level arm it appears identically on both jar launches, which therefore still match. That
 * is exactly the hole this class closes.
 *
 * <p>{@link Isolated} is not optional: this module runs JUnit CLASSES concurrently (root {@code pom.xml},
 * {@code junit.jupiter.execution.parallel.mode.classes.default=concurrent}), and a process-global
 * {@code System.setOut} would otherwise both swallow other classes' output and lose its own.
 *
 * <p>The control is {@code McpServerMain.serve(in, out, err, gateway)} because it is gate-free BY
 * CONSTRUCTION — which is what makes an unconditional write a DIFFERENCE. A control that merely switched
 * the gate off by a flag would not have that property, and a harness that drove {@code serve()} for both
 * arms would never execute the gate at all.
 */
@Isolated
class LaunchDispatchServeTest {

    private static final long FOUR_GIB = 4_294_967_296L;
    private static final long THREE_GIB = 3_221_225_472L;

    /** One gateway object, shared by both arms, so the served bytes cannot differ by construction. */
    private static final McpToolGateway GATEWAY = McpServerMain.gatewayForTier(false);

    private record Arm(int exitCode, byte[] stdout, String stderr, int unusedSupplierCalls) {
        List<String> advisoryLines() {
            return stderr.lines().filter(line -> line.startsWith("er.jvm.")).toList();
        }
    }

    private static byte[] cannedInput() throws Exception {
        Path input = DistributionTestRepository.repoRoot()
                .resolve("retrieval-distribution/src/test/resources/public-inputs/canned-serve-input.txt");
        assertThat(Files.isRegularFile(input))
                .as("the canned exchange both arms are driven from must exist: %s", input).isTrue();
        return Files.readAllBytes(input);
    }

    /**
     * Drives one arm with the capture streams installed as the PROCESS streams and restored in a
     * {@code finally}. {@code treatment=false} runs the gate-free control.
     */
    private Arm drive(boolean treatment, VmOptionSource source, String optIn) throws Exception {
        byte[] input = cannedInput();
        ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
        ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(outBytes, true, StandardCharsets.UTF_8);
        PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);
        AtomicInteger cliFacadeCalls = new AtomicInteger();
        Supplier<RetrievalCliFacade> countingFacade = () -> {
            cliFacadeCalls.incrementAndGet();
            throw new AssertionError("the CLI facade supplier must never be invoked on the serve branch");
        };
        PrintStream systemOut = System.out;
        PrintStream systemErr = System.err;
        int exitCode;
        try {
            System.setOut(out);
            System.setErr(err);
            exitCode = treatment
                    ? LaunchDispatch.run(new String[] {"serve"}, new ByteArrayInputStream(input), out, err,
                            source, JvmAdvisoryRenderer.standard(), optIn, () -> GATEWAY, countingFacade)
                    : McpServerMain.serve(new ByteArrayInputStream(input), out, err, GATEWAY);
        } finally {
            System.setOut(systemOut);
            System.setErr(systemErr);
        }
        out.flush();
        err.flush();
        return new Arm(exitCode, outBytes.toByteArray(), errBytes.toString(StandardCharsets.UTF_8),
                cliFacadeCalls.get());
    }

    /**
     * SC-006(a) — the treatment's stdout must be BYTE-identical to the gate-free control's, and the exit
     * codes identical. Any difference, including a single whitespace byte, fails: stdout carries the
     * JSON-RPC framing the client reads.
     */
    @Test
    void servePreludeWritesNotOneByteToStdout() throws Exception {
        VmOptionSource source = StubVmOptionSource.withHeap(THREE_GIB, "VM_CREATION").flagsOff();
        Arm control = drive(false, source, null);
        Arm treatment = drive(true, source, null);

        assertThat(treatment.stdout())
                .as("SC-006(a): stdout as BYTES against a control that contains no gate at all")
                .isEqualTo(control.stdout());
        assertThat(treatment.exitCode()).isEqualTo(control.exitCode());
        assertThat(control.stdout().length)
                .as("and the control actually served an exchange — two empty streams are also identical, "
                        + "and would instrument nothing")
                .isGreaterThan(1000);
        assertThat(treatment.advisoryLines())
                .as("meanwhile the gate DID speak, on stderr — otherwise this comparison would pass on a "
                        + "gate that never ran")
                .hasSize(3);
    }

    /** US3-1 — EXACTLY ONE advisory line per absent flag (sabotage vii: a second call site doubles them). */
    @Test
    void exactlyOneAdvisoryLinePerAbsentFlagReachesStderr() throws Exception {
        Arm arm = drive(true, StubVmOptionSource.withHeap(FOUR_GIB, "VM_CREATION").flagsOff(), null);

        assertThat(arm.advisoryLines())
                .as("US3-1: one line per absent flag and no heap line — the heap is PINNED by the stub at "
                        + "exactly 4 GiB, so the count stays exact on any host")
                .containsExactly(
                        "er.jvm.flag-absent: UseCompactObjectHeaders is available on this JVM and is not "
                                + "enabled. Remedy: add \"-XX:+UseCompactObjectHeaders\" to the MCP client "
                                + "config's args, or set JAVA_TOOL_OPTIONS",
                        "er.jvm.flag-absent: UseStringDeduplication is available on this JVM and is not "
                                + "enabled. Remedy: add \"-XX:+UseStringDeduplication\" to the MCP client "
                                + "config's args, or set JAVA_TOOL_OPTIONS");
    }

    /** US3-2 / FR-006 — zero lines when nothing is wrong, and the exchange is unaffected. */
    @Test
    void aSatisfiedJvmProducesNoAdvisoryAtAll() throws Exception {
        Arm arm = drive(true, StubVmOptionSource.withHeap(FOUR_GIB, "VM_CREATION").flagsOn(), null);
        assertThat(arm.advisoryLines()).isEmpty();
        assertThat(arm.exitCode()).isZero();
    }

    /**
     * US3-4 / R-2 — the opt-in does not reach this path. Not by default, and not under
     * {@code ER_JVM_GATE=strict}: the documented MCP config carries no flags, so a failing gate would
     * uninstall ER for its whole installed base at upgrade.
     */
    @Test
    void theOptInHasNoEffectWhatsoeverOnTheServeBranch() throws Exception {
        VmOptionSource violating = StubVmOptionSource.withHeap(THREE_GIB, "VM_CREATION").flagsOff();
        Arm without = drive(true, violating, null);
        Arm with = drive(true, violating, "strict");

        assertThat(with.exitCode())
                .as("R-2: serve returns the DISPATCH's code, always, unchanged")
                .isEqualTo(without.exitCode())
                .isZero();
        assertThat(with.stdout()).isEqualTo(without.stdout());
        assertThat(with.advisoryLines()).isEqualTo(without.advisoryLines());
    }

    /** US3-3 / FR-004 — the CLI-facade supplier is never invoked on this branch. Asserted, not assumed. */
    @Test
    void theCliFacadeSupplierIsNeverInvokedOnTheServeBranch() throws Exception {
        Arm arm = drive(true, StubVmOptionSource.withHeap(FOUR_GIB, "VM_CREATION").flagsOn(), null);
        assertThat(arm.unusedSupplierCalls())
                .as("laziness is the whole reason these are suppliers: an eager get() would build a CLI "
                        + "facade and a runtime factory on every serve launch that never uses one")
                .isZero();
    }

    /**
     * SC-013 / US3-6 — the probe fails open in all three shapes, and the stdout stays byte-identical to
     * the gate-free control in every one of them. The Error arm is the one a {@code catch (Exception)}
     * would miss.
     */
    @Test
    void everyProbeFailureShapeStillDispatchesWithUncorruptedStdout() throws Exception {
        Arm control = drive(false, StubVmOptionSource.withHeap(FOUR_GIB, "VM_CREATION"), null);
        List<VmOptionSource> failing = List.of(
                new StubVmOptionSource(),
                new StubVmOptionSource().throwing(new IllegalStateException("bean unavailable")),
                new StubVmOptionSource().throwing(new NoClassDefFoundError("jdk.management")));

        for (VmOptionSource source : failing) {
            Arm arm = drive(true, source, "strict");
            assertThat(arm.stdout())
                    .as("SC-013: serve completes the exchange and stdout is byte-identical to the control")
                    .isEqualTo(control.stdout());
            assertThat(arm.exitCode()).isZero();
            assertThat(arm.advisoryLines())
                    .as("FR-021.3: at most ONE probe-unavailable line, and it recommends no flag")
                    .hasSize(1);
            assertThat(arm.advisoryLines().get(0)).startsWith("er.jvm.probe-unavailable:");
            assertThat(arm.stderr()).doesNotContain("er.jvm.flag-absent");
        }
    }
}
