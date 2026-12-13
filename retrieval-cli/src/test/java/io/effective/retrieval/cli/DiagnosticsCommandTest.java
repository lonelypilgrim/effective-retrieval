package io.effective.retrieval.cli;

import io.effective.retrieval.cli.commands.DiagnosticsCommand;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class DiagnosticsCommandTest {
    @Test
    void diagnosticsCommandCanRequestRecoveryHints() {
        DiagnosticsCommand command = new DiagnosticsCommand("WARNING");

        assertThat(command.recoveryHintTypes()).containsExactly(
                "narrow_query",
                "try_surface",
                "continue",
                "inspect_artifact",
                "inspect_docs",
                "refresh_index",
                "adjust_bounds");
    }
}
