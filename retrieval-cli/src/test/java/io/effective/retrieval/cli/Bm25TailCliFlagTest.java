package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.RetrievalControls;
import org.junit.jupiter.api.Test;

/**
 * Feature 508 (FR-001, plan D8, T016): {@code --bm25-tail} reaches the search controls, its absence is the
 * record default (false), and it is valueless, so it never swallows the positional query. The served bytes
 * are shared with MCP through {@code SearchArtifactsTool.toPayload} ({@link CliSearchMcpParityTest}), so the
 * control reaching the facade is the whole CLI contract.
 */
class Bm25TailCliFlagTest {

    private final CliOptionProbe probe = new CliOptionProbe();

    @Test
    void theFlagTurnsTheControlOn() throws Exception {
        var call = probe.accepted("searchForAgent", "search", "submit refund", "--bm25-tail",
                "--module", "billing");
        RetrievalControls controls = (RetrievalControls) call.arguments().get(3);

        assertThat(call.arguments().get(0)).isEqualTo("submit refund");
        assertThat(controls.bm25Tail()).isTrue();
        // Valueless: the option after it still reads its own value.
        assertThat(call.arguments().get(2)).isEqualTo("billing");
    }

    @Test
    void withoutTheFlagTheControlIsOffAndEverythingElseIsUnchanged() throws Exception {
        RetrievalControls off = (RetrievalControls) probe.accepted("searchForAgent", "search", "submit refund")
                .arguments().get(3);
        RetrievalControls on = (RetrievalControls) probe.accepted("searchForAgent", "search", "submit refund",
                "--bm25-tail").arguments().get(3);

        assertThat(off.bm25Tail()).isFalse();
        assertThat(on.withBm25Tail(false)).isEqualTo(off);
    }

    @Test
    void itComposesWithTheDocSinkFlag() throws Exception {
        RetrievalControls both = (RetrievalControls) probe.accepted("searchForAgent", "search", "submit refund",
                "--doc-sink", "--bm25-tail").arguments().get(3);

        assertThat(both.bm25Tail()).isTrue();
        assertThat(both.docSink()).isTrue();
    }

    @Test
    void theUsageNamesTheFlag() {
        java.io.ByteArrayOutputStream err = new java.io.ByteArrayOutputStream();

        int exit = JavaRetrievalCli.execute(new String[] {"search"}, null,
                new java.io.PrintStream(new java.io.ByteArrayOutputStream()), new java.io.PrintStream(err));

        assertThat(exit).isEqualTo(2);
        assertThat(err.toString(java.nio.charset.StandardCharsets.UTF_8))
                .contains("[--bm25-tail] (508: full-text rows follow the multi-token probe's rows instead of being skipped)");
    }
}
