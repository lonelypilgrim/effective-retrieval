package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import org.apache.lucene.index.DirectoryReader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Ownership is a wrapper concern; the reusable command dispatcher retains its caller's facade. */
class OwnedCliInvocationTest {
    private static final String[] STATUS = {"status", "--format", "json"};
    private static final String[] GET = {"get", CliLifecycleFixture.SUBJECT, "--format", "json"};
    @TempDir Path temp;

    enum Outcome { SUCCESS, NO_ARGUMENTS, UNKNOWN_OPTION, OPERATION_FAILURE, FATAL_ERROR }

    static Stream<Arguments> dispatchOutcomes() {
        return Arrays.stream(Outcome.values()).flatMap(outcome -> Stream.of(false, true)
                .map(closeFailure -> Arguments.of(outcome, closeFailure)));
    }

    @ParameterizedTest(name = "{0}, cleanup throws={1}")
    @MethodSource("dispatchOutcomes")
    void closesExactlyOnceAfterDispatchAndPreservesResultOrPrimaryFailure(Outcome outcome,
                                                                       boolean closeFailure) {
        String[] args = switch (outcome) {
            case NO_ARGUMENTS -> new String[0];
            case UNKNOWN_OPTION -> new String[]{"status", "--bogus436", "value"};
            default -> STATUS;
        };
        RecordingFacade control = new RecordingFacade(outcome, false);
        Captured expected = new Captured();
        Throwable controlFailure = catchThrowable(() -> expected.code =
                JavaRetrievalCli.execute(args, control, expected.out, expected.err));
        assertThat(control.closeCalls).isZero();
        assertControlOutcome(outcome, control, expected, controlFailure);

        RecordingFacade owned = new RecordingFacade(outcome, closeFailure);
        Captured actual = new Captured();
        Throwable failure = catchThrowable(() -> actual.code =
                OwnedCliInvocation.execute(args, owned, actual.out, actual.err));

        if (outcome == Outcome.FATAL_ERROR) assertThat(failure).isSameAs(owned.fatal);
        else assertThat(failure).isNull();
        assertThat(actual.code).isEqualTo(expected.code);
        assertThat(actual.stdout()).isEqualTo(expected.stdout());
        assertThat(actual.stderr()).isEqualTo(expected.stderr());
        assertThat(owned.closeCalls).isEqualTo(1);
        assertThat(owned.events).containsExactlyElementsOf(
                outcome == Outcome.NO_ARGUMENTS || outcome == Outcome.UNKNOWN_OPTION
                        ? List.of("close") : List.of("status", "close"));
    }

    private static void assertControlOutcome(Outcome outcome, RecordingFacade control,
                                             Captured result, Throwable failure) {
        if (outcome == Outcome.FATAL_ERROR) {
            assertThat(failure).isSameAs(control.fatal);
            assertThat(result.stdout()).isEmpty();
            assertThat(result.stderr()).isEmpty();
            return;
        }
        assertThat(failure).isNull();
        switch (outcome) {
            case SUCCESS -> {
                assertThat(result.code).isZero();
                assertThat(result.stdout()).contains("\"ok\":true", "\"command\":\"status\"",
                        "\"artifactGenerationId\":\"generation-436\"").endsWith("\n");
                assertThat(result.stderr()).isEmpty();
            }
            case NO_ARGUMENTS -> {
                assertThat(result.code).isEqualTo(2);
                assertThat(result.stdout()).isEmpty();
                assertThat(result.stderr()).startsWith("Usage:");
            }
            case UNKNOWN_OPTION -> {
                assertThat(result.code).isEqualTo(2);
                assertThat(result.stdout()).isEmpty();
                assertThat(result.stderr()).isEqualTo("Unknown option: --bogus436 (command: status)\n");
            }
            case OPERATION_FAILURE -> {
                assertThat(result.code).isEqualTo(1);
                assertThat(result.stdout()).isEqualTo(
                        "{\"ok\":false,\"command\":\"status\",\"message\":\"primary status failure\"}\n");
                assertThat(result.stderr()).isEqualTo("Command failed: primary status failure\n");
            }
            case FATAL_ERROR -> throw new AssertionError("handled above");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"json", "plain"})
    void closedFacadeUsesExactExistingOperationalFailureContract(String format) {
        RetrievalCliFacade facade = new RetrievalCliFacade(new RetrievalService());
        facade.close();
        Captured result = new Captured();

        assertThat(OwnedCliInvocation.execute(new String[]{"status", "--format", format},
                facade, result.out, result.err)).isEqualTo(1);

        assertThat(result.stderr()).isEqualTo("Command failed: CLI facade is closed\n");
        assertThat(result.stdout()).isEqualTo(format.equals("json")
                ? "{\"ok\":false,\"command\":\"status\",\"message\":\"CLI facade is closed\"}\n" : "");
    }

    @Test
    void malformedArgumentsStillPrecedeClosedFacadeFailure() {
        RetrievalCliFacade facade = new RetrievalCliFacade(new RetrievalService());
        facade.close();
        Captured result = new Captured();

        assertThat(OwnedCliInvocation.execute(new String[]{"status", "--bogus436", "value", "--format", "json"},
                facade, result.out, result.err)).isEqualTo(2);

        assertThat(result.stdout()).isEmpty();
        assertThat(result.stderr()).isEqualTo("Unknown option: --bogus436 (command: status)\n");
    }

    static Stream<Arguments> facadeFreeCommands() {
        return Stream.of(
                Arguments.of(new String[]{"diagnostics", "--format", "json"}, "recoveryHintTypes"),
                Arguments.of(new String[]{"tool-docs", "search_artifacts", "--section", "params"}, "search_artifacts"));
    }

    @ParameterizedTest
    @MethodSource("facadeFreeCommands")
    void facadeFreeCommandsAcceptNullAndClosedFacade(String[] args, String witness) {
        Captured expected = new Captured();
        assertThat(JavaRetrievalCli.execute(args, null, expected.out, expected.err)).isZero();
        assertThat(expected.stdout()).contains(witness).endsWith("\n");
        assertThat(expected.stderr()).isEmpty();
        RetrievalCliFacade closed = new RetrievalCliFacade(new RetrievalService());
        closed.close();
        for (RetrievalCliFacade facade : Arrays.asList(null, closed)) {
            Captured actual = new Captured();
            assertThat(OwnedCliInvocation.execute(args, facade, actual.out, actual.err)).isZero();
            assertThat(actual.stdout()).isEqualTo(expected.stdout());
            assertThat(actual.stderr()).isEmpty();
        }
    }

    @Test
    void reusableExecuteLeavesRealFactoryBindingOpenUntilExplicitClose() throws Exception {
        CliLifecycleFixture fixture = new CliLifecycleFixture(temp.resolve("reusable"));
        RetrievalCliFacade facade = fixture.facade();
        facade.switchProject(fixture.root);
        RetrievalService active = CliLifecycleFixture.active(facade);
        DirectoryReader reader = CliLifecycleFixture.openReader(active);
        try {
            Captured first = new Captured();
            assertThat(JavaRetrievalCli.execute(GET, facade, first.out, first.err)).isZero();
            assertThat(reader.getRefCount()).isPositive();
            assertThat(CliLifecycleFixture.active(facade)).isSameAs(active);
            assertThat(first.stdout()).contains(CliLifecycleFixture.SUBJECT, fixture.generation);
            assertThat(first.stderr()).isEmpty();
            Captured second = new Captured();
            assertThat(JavaRetrievalCli.execute(GET, facade, second.out, second.err)).isZero();
            assertThat(reader.getRefCount()).isPositive();
            assertThat(second.stdout()).isEqualTo(first.stdout());
            assertThat(second.stderr()).isEmpty();

            facade.close();

            assertThat(reader.getRefCount()).isZero();
            assertThat(CliLifecycleFixture.active(facade)).isNull();
            assertThat(CliLifecycleFixture.activeRoot(facade)).isNull();
            assertThatThrownBy(facade::status).isExactlyInstanceOf(IllegalStateException.class)
                    .hasMessage("CLI facade is closed");
        } finally {
            active.release();
        }
    }

    @Test
    void ownedInvocationClosesRealBindingAfterRenderingCompleteResponse() throws Exception {
        CliLifecycleFixture fixture = new CliLifecycleFixture(temp.resolve("owned"));
        RetrievalCliFacade facade = fixture.facade();
        facade.switchProject(fixture.root);
        RetrievalService active = CliLifecycleFixture.active(facade);
        DirectoryReader reader = CliLifecycleFixture.openReader(active);
        try {
            Captured expected = new Captured();
            assertThat(JavaRetrievalCli.execute(GET, facade, expected.out, expected.err)).isZero();
            assertThat(expected.stdout()).contains(CliLifecycleFixture.SUBJECT, fixture.generation);
            assertThat(reader.getRefCount()).isPositive();
            Captured actual = new Captured();

            assertThat(OwnedCliInvocation.execute(GET, facade, actual.out, actual.err)).isZero();

            // Inspect the saved reader before any later service read could reopen it.
            assertThat(reader.getRefCount()).isZero();
            assertThat(CliLifecycleFixture.active(facade)).isNull();
            assertThat(CliLifecycleFixture.activeRoot(facade)).isNull();
            assertThat(actual.stdout()).isEqualTo(expected.stdout());
            assertThat(actual.stderr()).isEmpty();
            assertThatThrownBy(facade::status).isExactlyInstanceOf(IllegalStateException.class)
                    .hasMessage("CLI facade is closed");
        } finally {
            active.release();
        }
    }

    private static final class RecordingFacade extends RetrievalCliFacade {
        final Outcome outcome;
        final boolean closeFailure;
        final AssertionError fatal = new AssertionError("primary fatal dispatch");
        final List<String> events = new ArrayList<>();
        int closeCalls;

        RecordingFacade(Outcome outcome, boolean closeFailure) {
            super(new RetrievalService());
            this.outcome = outcome;
            this.closeFailure = closeFailure;
        }

        @Override public RetrievalStatus status() {
            events.add("status");
            if (outcome == Outcome.OPERATION_FAILURE) throw new IllegalStateException("primary status failure");
            if (outcome == Outcome.FATAL_ERROR) throw fatal;
            return new RetrievalStatus("generation-436", "generation-436", "FRESH", List.of());
        }

        @Override public void close() {
            events.add("close");
            closeCalls++;
            super.close();
            if (closeFailure) throw new IllegalStateException("secondary close failure");
        }
    }

    private static final class Captured {
        final ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
        final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
        final PrintStream out = new PrintStream(outBytes, true, StandardCharsets.UTF_8);
        final PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);
        int code = -1;

        String stdout() { return outBytes.toString(StandardCharsets.UTF_8); }
        String stderr() { return errBytes.toString(StandardCharsets.UTF_8); }
    }
}
