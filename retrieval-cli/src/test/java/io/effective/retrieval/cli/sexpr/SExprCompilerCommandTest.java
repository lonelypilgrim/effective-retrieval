package io.effective.retrieval.cli.sexpr;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.sexpr.SExprCompiler.CompiledInvocation;
import org.junit.jupiter.api.Test;

/**
 * Feature 184: the canonical command name each op compiles to, and that {@code argv[0]} always equals
 * {@code command} (so {@code q} re-invokes the dispatcher exactly as a top-level CLI call).
 */
class SExprCompilerCommandTest {

    private static CompiledInvocation compile(String expr) {
        SExprForm form = SExprParser.parse(expr);
        SExprValidator.validate(form);
        return SExprCompiler.compile(form);
    }

    private static void assertCommand(String expr, String command) {
        CompiledInvocation inv = compile(expr);
        assertThat(inv.command()).as(expr).isEqualTo(command);
        assertThat(inv.argv()[0]).as(expr + " argv[0]").isEqualTo(command);
    }

    @Test
    void eachOpRoutesToItsCanonicalCommand() {
        assertCommand("(find X)", "search");
        assertCommand("(related X)", "impact");
        assertCommand("(change-packet X)", "fix-context");
        assertCommand("(trace X :to Y)", "traverse");
        assertCommand("(trace :entrypoint E)", "trace-boundary-flow");
        assertCommand("(trace :table T)", "trace-boundary-flow");
        // Feature 189 REWRITE: bare `(validate X)` is now a compile error (missing_key); the routing
        // assertion uses the completable with-intent form (FR-001).
        assertCommand("(validate X :intent rename)", "validate-refactoring");
        assertCommand("(tests-for X)", "recommend-tests");
        assertCommand("(risk X)", "risk");
        assertCommand("(explain X)", "explain");
    }

    @Test
    void minimalFormsEmitOnlyCommandAndTarget() {
        assertThat(compile("(find X)").argv()).containsExactly("search", "X");
        assertThat(compile("(related X)").argv()).containsExactly("impact", "X");
        assertThat(compile("(change-packet X)").argv()).containsExactly("fix-context", "X");
        assertThat(compile("(tests-for X)").argv()).containsExactly("recommend-tests", "X");
        assertThat(compile("(risk X)").argv()).containsExactly("risk", "X");
        assertThat(compile("(explain X)").argv()).containsExactly("explain", "X");
        // Feature 189 REWRITE: validate's minimal COMPILABLE form requires `:intent` (it carries the
        // REQUIRED --change-type flag); the bare form's missing_key contract lives in the argv/matrix tests.
        assertThat(compile("(validate X :intent rename)").argv())
                .containsExactly("validate-refactoring", "X", "--change-type", "rename");
    }

    @Test
    void traceToFromSecondPositionalEqualsToKey() {
        // The `:to` key and a 2nd bare positional produce the same traverse argv.
        assertThat(compile("(trace A :to B)").argv()).containsExactly("traverse", "A", "B");
        assertThat(compile("(trace A B)").argv()).containsExactly("traverse", "A", "B");
    }

    @Test
    void traceKeyToTakesPrecedenceWhenBothFormsPresent() {
        // A `:to` key wins over a 2nd positional (deterministic; key is the documented form).
        assertThat(compile("(trace A B :to C)").argv()).containsExactly("traverse", "A", "C");
    }

    @Test
    void explainSecondPositionalBecomesToArgument() {
        assertThat(compile("(explain A B)").argv()).containsExactly("explain", "A", "B");
    }
}
