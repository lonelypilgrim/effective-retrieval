package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedRequest;
import io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedResult;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 191 (FR-023) — the {@code find-unreferenced} CLI command surface: argument routing into the
 * shared request (raw limit, all flags), JSON default via the shared payload mapping, the plain-format
 * rendering (entries + diagnostics + caveat), and usage errors before any facade call.
 */
class FindUnreferencedCommandTest {

    /** A facade double capturing the request and returning a canned result (no index needed). */
    private static final class CapturingFacade extends RetrievalCliFacade {
        FindUnreferencedRequest captured;
        FindUnreferencedResult canned;

        CapturingFacade(FindUnreferencedResult canned) {
            super(new RetrievalService());
            this.canned = canned;
        }

        @Override
        public FindUnreferencedResult findUnreferenced(FindUnreferencedRequest request) {
            this.captured = request;
            return canned;
        }
    }

    private static FindUnreferencedResult cannedOk() {
        return new FindUnreferencedResult(FindUnreferencedResult.STATUS_OK, "no_incoming", "art-1",
                "graph-1", "FRESH", new LinkedHashMap<>(), 2,
                List.of(new FindUnreferencedResult.Entry("java.method:com.acme.A#m()", "java.method",
                        "m", "com.acme.A#m", "root")),
                1, "NEXT", FindUnreferencedReadModelCaveat(),
                new FindUnreferencedResult.Provenance(List.of("calls"), List.of("java-source")), false,
                List.of(new Diagnostic("find_unreferenced.kind_not_coverable", DiagnosticSeverity.WARN,
                        "not coverable", List.of(), null, List.of(), "drop the filter", "art-1",
                        "find-unreferenced")));
    }

    private static String FindUnreferencedReadModelCaveat() {
        return io.effective.retrieval.core.runtime.unreferenced.FindUnreferencedReadModel.CAVEAT;
    }

    private record Invocation(int exitCode, String stdout, String stderr) {
    }

    private static Invocation invoke(RetrievalCliFacade facade, String... args) {
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        int exit = JavaRetrievalCli.execute(args, facade,
                new PrintStream(stdout, true, StandardCharsets.UTF_8),
                new PrintStream(stderr, true, StandardCharsets.UTF_8));
        return new Invocation(exit, stdout.toString(StandardCharsets.UTF_8),
                stderr.toString(StandardCharsets.UTF_8));
    }

    @Test
    void allFlagsRouteIntoTheSharedRequestWithRawLimit() {
        CapturingFacade facade = new CapturingFacade(cannedOk());

        Invocation invocation = invoke(facade, "find-unreferenced", "--mode", "no_incoming",
                "--link-type", "calls", "--kind", "java.method", "--module", "org.x.*",
                "--path", "src/**", "--limit", "75", "--cursor", "TOKEN");

        assertThat(invocation.exitCode()).isZero();
        assertThat(facade.captured.mode()).isEqualTo("no_incoming");
        assertThat(facade.captured.linkType()).isEqualTo("calls");
        assertThat(facade.captured.kind()).isEqualTo("java.method");
        assertThat(facade.captured.moduleGlob()).isEqualTo("org.x.*");
        assertThat(facade.captured.pathGlob()).isEqualTo("src/**");
        assertThat(facade.captured.limit()).isEqualTo("75"); // RAW — one validation seam.
        assertThat(facade.captured.cursor()).isEqualTo("TOKEN");
    }

    @Test
    void jsonIsTheDefaultFormatAndUsesTheSharedPayloadMapping() {
        Invocation invocation = invoke(new CapturingFacade(cannedOk()),
                "find-unreferenced", "--mode", "no_incoming");

        assertThat(invocation.exitCode()).isZero();
        assertThat(invocation.stdout())
                .contains("\"status\":\"ok\"")
                .contains("\"totalMatched\":2")
                .contains("\"nextCursor\":\"NEXT\"")
                .contains("\"artifactId\":\"java.method:com.acme.A#m()\"");
    }

    @Test
    void plainFormatRendersEntriesDiagnosticsAndTheCaveat() {
        Invocation invocation = invoke(new CapturingFacade(cannedOk()),
                "find-unreferenced", "--mode", "no_incoming", "--format", "plain");

        assertThat(invocation.exitCode()).isZero();
        assertThat(invocation.stdout())
                .contains("status=ok mode=no_incoming totalMatched=2 returned=1 nextCursor=NEXT")
                .contains("java.method:com.acme.A#m() [java.method] module=root")
                .contains("diagnostic: find_unreferenced.kind_not_coverable - not coverable")
                .contains("caveat: ");
    }

    @Test
    void missingModeIsAUsageErrorBeforeAnyFacadeCall() {
        CapturingFacade facade = new CapturingFacade(cannedOk());

        Invocation invocation = invoke(facade, "find-unreferenced", "--limit", "5");

        assertThat(invocation.exitCode()).isEqualTo(2);
        assertThat(invocation.stderr()).contains("Missing required option: --mode");
        assertThat(facade.captured).isNull(); // rejected BEFORE the service call.
    }

    @Test
    void unknownOptionIsAUsageError() {
        CapturingFacade facade = new CapturingFacade(cannedOk());
        Invocation valid = invoke(facade, "find-unreferenced", "--mode", "no_incoming");
        assertThat(valid.exitCode()).isZero();
        assertThat(facade.captured.mode()).isEqualTo("no_incoming");
        facade.captured = null;

        Invocation invocation = invoke(facade, "find-unreferenced", "--mode", "no_incoming", "--bogus");

        assertThat(invocation.exitCode()).isEqualTo(2);
        assertThat(invocation.stderr()).isEqualTo(
                "Unknown option: --bogus (command: find-unreferenced)" + System.lineSeparator());
        assertThat(invocation.stdout()).isEmpty();
        assertThat(facade.captured).isNull();
    }
}
