package io.effective.retrieval.cli.sexpr;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * Feature 184 (T023/US3, SC-003): the same S-expr string compiles to the identical argv across repeated
 * runs, and reordered {@code :key} inputs produce the identical FIXED-order argv (FR-012).
 */
class SExprDeterminismTest {

    private static String[] argv(String expr) {
        SExprForm form = SExprParser.parse(expr);
        SExprValidator.validate(form);
        return SExprCompiler.compile(form).argv();
    }

    @Test
    void sameStringYieldsIdenticalArgvAcrossManyRuns() {
        for (String expr : new String[]{
                "(find X :kind java.class :format json)",
                "(related Y :depth 2)",
                "(change-packet Z :budget 4096 :intent rename)",
                "(trace A :to B :depth 6)",
                "(trace :entrypoint E :depth 3)",
                "(validate V :intent rename)", // 189: bare validate is now a compile error (missing_key)
                "(tests-for T)",
                "(risk R :projectRoot `/srv/openmrs`)",
                "(explain A B :format json)"}) {
            String[] first = argv(expr);
            for (int i = 0; i < 5; i++) {
                assertThat(argv(expr)).as(expr).containsExactly(first);
            }
        }
    }

    @Test
    void reorderedKeysProduceIdenticalFixedOrderArgv() {
        String[] a = argv("(find X :kind k :producer p :path pp :module m :cursor c :format f)");
        String[] b = argv("(find X :format f :cursor c :module m :path pp :producer p :kind k)");
        assertThat(a).containsExactly(b);
        assertThat(a).containsExactly("search", "X", "--kind", "k", "--producer", "p", "--path", "pp",
                "--module", "m", "--cursor", "c", "--format", "f");
    }

    @Test
    void backtickValueIsDeterministic() {
        String[] a = argv("(risk R :projectRoot `/srv/openmrs path`)");
        String[] b = argv("(risk R :projectRoot `/srv/openmrs path`)");
        assertThat(a).containsExactly(b);
    }

    @Test
    void boundaryTraceFlagOrderIsFixedRegardlessOfSourceOrder() {
        String[] a = argv("(trace :depth 5 :entrypoint E)");
        String[] b = argv("(trace :entrypoint E :depth 5)");
        assertThat(a).containsExactly(b);
        assertThat(a).containsExactly("trace-boundary-flow", "--entrypoint", "E", "--max-depth", "5");
    }

    @Test
    void traceTraverseFlagOrderIsFixedRegardlessOfSourceOrder() {
        String[] a = argv("(trace A :format json :depth 2 :to B)");
        String[] b = argv("(trace A :to B :depth 2 :format json)");
        assertThat(a).containsExactly(b);
        assertThat(a).containsExactly("traverse", "A", "B", "--max-depth", "2", "--format", "json");
    }

    @Test
    void validateChangeTypeArgvIsStableAcrossRepeatedCompiles() {
        // Feature 189: the validate intent→--change-type mapping is a pure function of the input.
        String[] first = argv("(validate PSImpl#save :intent signature-change)");
        assertThat(first).containsExactly(
                "validate-refactoring", "PSImpl#save", "--change-type", "signature-change");
        for (int i = 0; i < 5; i++) {
            assertThat(argv("(validate PSImpl#save :intent signature-change)")).containsExactly(first);
        }
    }

    @Test
    void changePacketFlagOrderIsFixedRegardlessOfSourceOrder() {
        String[] a = argv("(change-packet Z :intent rename :budget 4096)");
        String[] b = argv("(change-packet Z :budget 4096 :intent rename)");
        assertThat(a).containsExactly(b);
        assertThat(a).containsExactly("fix-context", "Z", "--token-budget", "4096", "--intent", "rename");
    }
}
