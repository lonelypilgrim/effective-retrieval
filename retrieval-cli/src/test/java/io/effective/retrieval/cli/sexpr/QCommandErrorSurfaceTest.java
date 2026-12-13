package io.effective.retrieval.cli.sexpr;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.CliTestFixture;
import io.effective.retrieval.cli.CliTestFixture.Invocation;
import io.effective.retrieval.cli.CliTestFixture.StubFacade;
import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import org.junit.jupiter.api.Test;

/**
 * Feature 184 (T018/US2, FR-013/FR-015): a malformed {@code q} input returns exit code 2, dispatches NO
 * tool (the recording facade's counter stays zero), and in {@code --format json} mode emits the strict
 * {@code {error, at, suggestion}} envelope on stdout.
 */
class QCommandErrorSurfaceTest {

    /** A facade that counts every dispatch the 8 ops could route to. Zero ⇒ no tool was dispatched. */
    private static final class RecordingFacade extends StubFacade {
        int dispatches;

        @Override
        public AgentNavigationResponse<RankedResult> searchForAgent(
                String query, String kindFilter, String moduleFilter, RetrievalControls controls) {
            dispatches++;
            return super.searchForAgent(query, kindFilter, moduleFilter, controls);
        }

        @Override
        public ImpactResult impact(ImpactQuery query) {
            dispatches++;
            return super.impact(query);
        }

        @Override
        public RetrievalService.TraverseResult traverse(RetrievalService.TraverseQuery query) {
            dispatches++;
            return super.traverse(query);
        }

        // Feature 189: validate is now dispatchable — count it so the no-dispatch guard covers
        // the missing/blank-`:intent` compile errors too.
        @Override
        public io.effective.retrieval.core.runtime.validate.ValidationResult validateRefactoring(
                String subjectId, String changeType, String newName, String newSignature, String newPath,
                boolean includeInferred) {
            dispatches++;
            return super.validateRefactoring(subjectId, changeType, newName, newSignature, newPath,
                    includeInferred);
        }
    }

    // Feature 189 REWRITE: `(validate X :intent rename)` left the malformed list (it now COMPILES,
    // FR-002); the validate compile errors that replaced it — missing `:intent` (missing_key) and
    // blank `:intent` (compiler-side missing_value) — joined it (FR-003, no dispatch).
    @Test
    void malformedInputReturnsUsageAndDispatchesNothing() {
        for (String malformed : new String[]{
                "(frobnicate X)", "(find :kind java.class)", "(find X :kind a :kind b)",
                "(find X :kind", "(find (x))", "(find X) extra", "(trace :entrypoint E :table T)",
                "(validate X)", "(validate X :intent ``)", "(validate X :intent ` `)",
                "(validate :intent rename)", "(risk)", "(risk :projectRoot `/srv`)"}) {
            RecordingFacade facade = new RecordingFacade();
            Invocation invocation = CliTestFixture.run(facade, "q", malformed);
            assertThat(invocation.exitCode()).as(malformed).isEqualTo(2);
            assertThat(facade.dispatches).as("no dispatch for " + malformed).isZero();
        }
    }

    @Test
    void textModeWritesOneLinerToStderrAndKeepsStdoutEmpty() {
        Invocation invocation = CliTestFixture.run(CliTestFixture.facade(), "q", "--format", "plain", "(fnd X)");
        assertThat(invocation.exitCode()).isEqualTo(2);
        assertThat(invocation.stdout()).isEmpty();
        assertThat(invocation.stderr()).isEqualTo("error: unknown_op at 2: did you mean `find`?\n");
    }

    @Test
    void jsonModeWritesStrictEnvelopeToStdout() {
        Invocation invocation = CliTestFixture.run(CliTestFixture.facade(), "q", "--format", "json", "(fnd X)");
        assertThat(invocation.exitCode()).isEqualTo(2);
        assertThat(invocation.stdout()).isEqualTo(
                "{\"error\":\"unknown_op\",\"at\":2,\"suggestion\":\"did you mean `find`?\"}\n");
    }

    @Test
    void emptyExprArgumentIsEmptyInput() {
        Invocation invocation = CliTestFixture.run(CliTestFixture.facade(), "q", "--format", "json", "   ");
        assertThat(invocation.exitCode()).isEqualTo(2);
        assertThat(invocation.stdout()).contains("\"error\":\"empty_input\"");
    }

    @Test
    void missingExprArgumentIsEmptyInput() {
        Invocation invocation = CliTestFixture.run(CliTestFixture.facade(), "q", "--format", "json");
        assertThat(invocation.exitCode()).isEqualTo(2);
        assertThat(invocation.stdout()).contains("\"error\":\"empty_input\"");
    }
}
