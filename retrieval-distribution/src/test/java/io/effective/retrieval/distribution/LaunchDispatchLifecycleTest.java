package io.effective.retrieval.distribution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.cli.JavaRetrievalCli;
import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.McpToolGateway;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** Feature 436: the shipped launcher's facade supplier transfers ownership for one CLI invocation. */
class LaunchDispatchLifecycleTest {
    private static final long FOUR_GIB = 4_294_967_296L;
    private static final String[] STATUS = {"status", "--format", "json"};

    @Test
    void successfulStatusClosesAfterDispatchAndPreservesCallerOwnedOutput() {
        RecordingFacade control = new RecordingFacade();
        Captured expected = new Captured();
        assertThat(JavaRetrievalCli.execute(STATUS, control, expected.out, expected.err)).isZero();
        assertThat(control.events).containsExactly("status");
        assertThat(expected.stdout()).contains("\"artifactGenerationId\":\"generation-436\"");
        assertThat(expected.stderr()).isEmpty();

        RecordingFacade owned = new RecordingFacade();
        Captured actual = new Captured();
        AtomicInteger supplied = new AtomicInteger();
        int code = launch(STATUS, actual, healthyVm(), null, () -> {
            supplied.incrementAndGet();
            return owned;
        });

        assertThat(code).isZero();
        assertThat(actual.stdout()).isEqualTo(expected.stdout());
        assertThat(actual.stderr()).isEqualTo(expected.stderr());
        assertThat(supplied.get()).isEqualTo(1);
        assertThat(owned.events).containsExactly("status", "close");
        assertThat(owned.closeCalls).isEqualTo(1);
        assertThat(control.closeCalls).isZero();
    }

    static Stream<Arguments> usagePaths() {
        return Stream.of(
                Arguments.of("before dispatch", new String[0]),
                Arguments.of("inside option parsing", new String[]{"status", "--bogus436", "value"}));
    }

    @ParameterizedTest(name = "closes on usage failure {0}")
    @MethodSource("usagePaths")
    void usageFailuresCloseEvenWhenNoFacadeOperationWasInvoked(String boundary, String[] args) {
        Captured expected = new Captured();
        RecordingFacade control = new RecordingFacade();
        assertThat(JavaRetrievalCli.execute(args, control, expected.out, expected.err)).isEqualTo(2);
        assertThat(control.events).isEmpty();
        if (args.length != 0) {
            assertThat(expected.stderr()).isEqualTo("Unknown option: --bogus436 (command: status)"
                    + System.lineSeparator());
        } else {
            assertThat(expected.stderr()).startsWith("Usage:");
        }

        RecordingFacade owned = new RecordingFacade();
        Captured actual = new Captured();
        int code = launch(args, actual, healthyVm(), null, () -> owned);

        assertThat(code).isEqualTo(2);
        assertThat(actual.stdout()).isEmpty();
        assertThat(actual.stderr()).isEqualTo(expected.stderr());
        assertThat(owned.events).containsExactly("close");
        assertThat(owned.closeCalls).isEqualTo(1);
        assertThat(control.closeCalls).isZero();
    }

    @Test
    void operationalFailureClosesAndTakesPrecedenceOverTheStrictGate() {
        RecordingFacade owned = new RecordingFacade();
        owned.statusFailure = new IllegalStateException("status failed 436");
        Captured actual = new Captured();
        StubVmOptionSource source = unhealthyVm();

        int code = launch(STATUS, actual, source, "strict", () -> owned);

        assertThat(code).isEqualTo(1);
        assertThat(actual.stdout()).isEqualTo(
                "{\"ok\":false,\"command\":\"status\",\"message\":\"status failed 436\"}\n");
        assertThat(actual.stderr()).isEqualTo(advisories(source)
                + "Command failed: status failed 436" + System.lineSeparator());
        assertThat(owned.events).containsExactly("status", "close");
        assertThat(owned.closeCalls).isEqualTo(1);
    }

    @Test
    void fatalDispatchErrorStillClosesAndPropagatesByIdentity() {
        AssertionError original = new AssertionError("fatal dispatch 436");
        RecordingFacade owned = new RecordingFacade();
        owned.statusError = original;
        Captured actual = new Captured();

        assertThatThrownBy(() -> launch(STATUS, actual, healthyVm(), null, () -> owned))
                .isSameAs(original);

        assertThat(actual.stdout()).isEmpty();
        assertThat(actual.stderr()).isEmpty();
        assertThat(owned.events).containsExactly("status", "close");
        assertThat(owned.closeCalls).isEqualTo(1);
    }

    @Test
    void successfulDispatchClosesBeforeStrictGateReturnsThree() {
        Captured expected = new Captured();
        RecordingFacade control = new RecordingFacade();
        assertThat(JavaRetrievalCli.execute(STATUS, control, expected.out, expected.err)).isZero();
        RecordingFacade owned = new RecordingFacade();
        Captured actual = new Captured();
        StubVmOptionSource source = unhealthyVm();

        int code = launch(STATUS, actual, source, "strict", () -> owned);

        assertThat(code).isEqualTo(3);
        assertThat(actual.stdout()).isEqualTo(expected.stdout());
        assertThat(actual.stderr()).isEqualTo(advisories(source));
        assertThat(owned.events).containsExactly("status", "close");
        assertThat(owned.closeCalls).isEqualTo(1);
        assertThat(control.closeCalls).isZero();
    }

    @Test
    void nullFacadePreservesFacadeFreeCommandOutput() {
        String[] args = {"diagnostics", "--format", "json"};
        Captured expected = new Captured();
        assertThat(JavaRetrievalCli.execute(args, null, expected.out, expected.err)).isZero();
        assertThat(expected.stdout()).startsWith("{").endsWith("\n");
        assertThat(expected.stderr()).isEmpty();
        Captured actual = new Captured();
        AtomicInteger supplied = new AtomicInteger();

        int code = launch(args, actual, healthyVm(), null, () -> {
            supplied.incrementAndGet();
            return null;
        });

        assertThat(code).isZero();
        assertThat(actual.stdout()).isEqualTo(expected.stdout());
        assertThat(actual.stderr()).isEmpty();
        assertThat(supplied.get()).isEqualTo(1);
    }

    @Test
    void throwingSupplierPropagatesItsOriginalException() {
        RuntimeException original = new IllegalStateException("factory failed 436");
        AtomicInteger supplied = new AtomicInteger();
        Captured actual = new Captured();

        assertThatThrownBy(() -> launch(STATUS, actual, healthyVm(), null, () -> {
            supplied.incrementAndGet();
            throw original;
        })).isSameAs(original);

        assertThat(supplied.get()).isEqualTo(1);
        assertThat(actual.stdout()).isEmpty();
        assertThat(actual.stderr()).isEmpty();
    }

    @Test
    void serveDoesNotAcquireACliFacadeEvenWhenGatewayCreationFails() {
        RuntimeException original = new IllegalStateException("gateway failed 436");
        AtomicInteger gatewayCalls = new AtomicInteger();
        AtomicInteger facadeCalls = new AtomicInteger();
        Captured actual = new Captured();

        assertThatThrownBy(() -> LaunchDispatch.run(new String[]{"serve"},
                new ByteArrayInputStream(new byte[0]), actual.out, actual.err, healthyVm(),
                JvmAdvisoryRenderer.standard(), "strict", () -> {
                    gatewayCalls.incrementAndGet();
                    throw original;
                }, () -> {
                    facadeCalls.incrementAndGet();
                    throw new AssertionError("serve must not acquire a CLI facade");
                })).isSameAs(original);

        assertThat(gatewayCalls.get()).isEqualTo(1);
        assertThat(facadeCalls.get()).isZero();
        assertThat(actual.stdout()).isEmpty();
        assertThat(actual.stderr()).isEmpty();
    }

    private static int launch(String[] args, Captured captured, VmOptionSource source, String optIn,
                              Supplier<RetrievalCliFacade> facadeSupplier) {
        Supplier<McpToolGateway> noGateway = () -> {
            throw new AssertionError("CLI invocation must not acquire an MCP gateway");
        };
        return LaunchDispatch.run(args, new ByteArrayInputStream(new byte[0]), captured.out, captured.err,
                source, JvmAdvisoryRenderer.standard(), optIn, noGateway, facadeSupplier);
    }

    private static StubVmOptionSource healthyVm() {
        return StubVmOptionSource.withHeap(FOUR_GIB, "VM_CREATION").flagsOn();
    }

    private static StubVmOptionSource unhealthyVm() {
        return StubVmOptionSource.withHeap(FOUR_GIB, "VM_CREATION").flagsOff();
    }

    private static String advisories(VmOptionSource source) {
        return String.join(System.lineSeparator(), JvmAdvisoryRenderer.standard().render(
                JvmMemoryGate.evaluate(source, JvmMemoryGate.EntryPoint.CLI))) + System.lineSeparator();
    }

    private static final class Captured {
        private final ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
        private final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
        private final PrintStream out = new PrintStream(outBytes, true, StandardCharsets.UTF_8);
        private final PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);

        String stdout() { return outBytes.toString(StandardCharsets.UTF_8); }
        String stderr() { return errBytes.toString(StandardCharsets.UTF_8); }
    }

    private static final class RecordingFacade extends RetrievalCliFacade {
        private final List<String> events = new ArrayList<>();
        private RuntimeException statusFailure;
        private Error statusError;
        private int closeCalls;

        RecordingFacade() { super(new RetrievalService()); }

        @Override
        public RetrievalStatus status() {
            events.add("status");
            if (statusFailure != null) throw statusFailure;
            if (statusError != null) throw statusError;
            return new RetrievalStatus("generation-436", "generation-436", "FRESH", List.of());
        }

        // Intentionally no @Override: this RED test compiles before facade.close() is introduced.
        // Do not call super: this observer measures the launcher's invocation, not base cleanup.
        public void close() {
            events.add("close");
            closeCalls++;
        }
    }
}
