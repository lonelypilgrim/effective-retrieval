package io.effective.retrieval.cli;

import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.FileList;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Neighbor;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.NeighborList;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Subject;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Uncertainty;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 086 (FR-016/FR-017) — the {@code fix-context} CLI command is routed by {@link JavaRetrievalCli}:
 * the positional artifact id + optional {@code --project-root} reach the shared facade, the rendered packet
 * goes to stdout, and a missing artifact id is rejected with usage on stderr WITHOUT calling the facade.
 */
class FixContextCliDispatchTest {

    private static final String SUBJECT = "java.method:com.example.Svc#m()";

    private static final class CapturingFixContextFacade extends RetrievalCliFacade {
        String capturedSubject;
        Path capturedRoot;
        int calls;

        CapturingFixContextFacade() {
            super(new RetrievalService());
        }

        // Feature 168: the CLI now routes through the budget/intent overloads (no token budget when absent).
        @Override
        public FixContextPacket assembleFixContext(String subjectId,
                Integer tokenBudget, io.effective.retrieval.core.runtime.fixcontext.Intent intent) {
            this.capturedSubject = subjectId;
            this.calls++;
            return okPacket();
        }

        @Override
        public FixContextPacket assembleFixContext(String subjectId,
                Integer tokenBudget, io.effective.retrieval.core.runtime.fixcontext.Intent intent,
                Path projectRoot) {
            this.capturedRoot = projectRoot;
            return assembleFixContext(subjectId, tokenBudget, intent);
        }

        private static FixContextPacket okPacket() {
            Subject subject = new Subject(SUBJECT, "m", "com.example.Svc#m()", "java.method",
                    "java.class:com.example.Svc", "a/Svc.java", 10, 20, "EXACT");
            Neighbor callee = new Neighbor("java.method:com.example.B#b()", "java.method", "b", "INFERRED",
                    "declaring-class-fallback", 3, false);
            return new FixContextPacket(FixContextPacket.STATUS_OK, subject,
                    new NeighborList(List.of(), false, 0, null),
                    new NeighborList(List.of(callee), false, 0, null),
                    null, true, new FileList(List.of("a/Svc.java"), false, 0, null),
                    new FileList(List.of(), false, 0, null), new Uncertainty(1, 0, 1, 0), null, null,
                    FixContextPacket.CrossModule.EMPTY, null, null);
        }
    }

    @Test
    void fixContextRoutesSubjectAndProjectRootThroughTheFacadeAndRendersToStdout() {
        CapturingFixContextFacade facade = new CapturingFixContextFacade();

        // 126: use --format plain to get the human text rendering (default is now JSON)
        Invocation invocation = invoke(facade, "fix-context", SUBJECT, "--project-root", "/tmp/proj",
                "--format", "plain");

        assertThat(invocation.exitCode()).isZero();
        assertThat(facade.calls).isEqualTo(1);
        assertThat(facade.capturedSubject).isEqualTo(SUBJECT);
        assertThat(facade.capturedRoot).isEqualTo(Path.of("/tmp/proj"));
        assertThat(invocation.stdout()).contains("fix-context for " + SUBJECT);
        assertThat(invocation.stdout()).contains("java.method:com.example.B#b()  "
                + "[INFERRED, declaring-class-fallback, candidates=3]");
        // Feature 168 (INTENDED re-baseline): the legacy coverage block is superseded by testView; this packet
        // has no testView (legacy ctor) so no coverage/testView block renders.
        assertThat(invocation.stdout()).doesNotContain("coverage (GAP");
    }

    @Test
    void fixContextWithoutProjectRootUsesTheActiveBindingPath() {
        CapturingFixContextFacade facade = new CapturingFixContextFacade();

        Invocation invocation = invoke(facade, "fix-context", SUBJECT);

        assertThat(invocation.exitCode()).isZero();
        assertThat(facade.calls).isEqualTo(1);
        assertThat(facade.capturedRoot).isNull();
        assertThat(facade.capturedSubject).isEqualTo(SUBJECT);
    }

    @Test
    void fixContextRejectsMissingArtifactIdWithUsageAndWithoutCallingTheFacade() {
        CapturingFixContextFacade facade = new CapturingFixContextFacade();

        Invocation invocation = invoke(facade, "fix-context");

        assertThat(invocation.exitCode()).isEqualTo(2);
        assertThat(invocation.stderr()).contains("Missing required argument: artifact-id");
        assertThat(invocation.stderr()).contains("fix-context <artifact-id>");
        assertThat(facade.calls).isZero();
        assertThat(invocation.stdout()).isEmpty();
    }

    private static Invocation invoke(RetrievalCliFacade facade, String... args) {
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        int exitCode = JavaRetrievalCli.execute(args, facade,
                new PrintStream(stdout, true, StandardCharsets.UTF_8),
                new PrintStream(stderr, true, StandardCharsets.UTF_8));
        return new Invocation(exitCode, stdout.toString(StandardCharsets.UTF_8),
                stderr.toString(StandardCharsets.UTF_8));
    }

    private record Invocation(int exitCode, String stdout, String stderr) {
    }
}
