package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.RetrievalControls;
import org.junit.jupiter.api.Test;

/**
 * Feature 506 (FR-001, plan D7, T014): {@code --doc-sink} reaches the search controls, its absence is the
 * record default (false), and it is valueless, so it never swallows the positional query. The served
 * bytes are shared with MCP through {@code SearchArtifactsTool.toPayload} ({@link CliSearchMcpParityTest}),
 * so the control reaching the facade is the whole CLI contract.
 */
class DocSinkCliFlagTest {

    private final CliOptionProbe probe = new CliOptionProbe();

    @Test
    void theFlagTurnsTheControlOn() throws Exception {
        var call = probe.accepted("searchForAgent", "search", "order retry", "--doc-sink",
                "--module", "billing");
        RetrievalControls controls = (RetrievalControls) call.arguments().get(3);

        assertThat(call.arguments().get(0)).isEqualTo("order retry");
        assertThat(controls.docSink()).isTrue();
        // Valueless: the option after it still reads its own value.
        assertThat(call.arguments().get(2)).isEqualTo("billing");
    }

    @Test
    void withoutTheFlagTheControlIsOffAndEverythingElseIsUnchanged() throws Exception {
        RetrievalControls off = (RetrievalControls) probe.accepted("searchForAgent", "search", "order retry")
                .arguments().get(3);
        RetrievalControls on = (RetrievalControls) probe.accepted("searchForAgent", "search", "order retry",
                "--doc-sink").arguments().get(3);

        assertThat(off.docSink()).isFalse();
        assertThat(on.withDocSink(false)).isEqualTo(off);
    }

    @Test
    void theUsageNamesTheFlag() {
        java.io.ByteArrayOutputStream err = new java.io.ByteArrayOutputStream();

        int exit = JavaRetrievalCli.execute(new String[] {"search"}, null,
                new java.io.PrintStream(new java.io.ByteArrayOutputStream()), new java.io.PrintStream(err));

        assertThat(exit).isEqualTo(2);
        assertThat(err.toString(java.nio.charset.StandardCharsets.UTF_8))
                .contains("[--doc-sink] (506: lexical doc.* rows move below code rows; order only)");
    }
}
