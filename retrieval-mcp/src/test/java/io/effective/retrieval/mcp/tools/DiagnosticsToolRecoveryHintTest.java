package io.effective.retrieval.mcp.tools;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class DiagnosticsToolRecoveryHintTest {
    @Test
    void diagnosticsToolExposesStableRecoveryHintTypes() {
        assertThat(new DiagnosticsTool().recoveryHintTypes()).containsExactly(
                "narrow_query",
                "try_surface",
                "continue",
                "inspect_artifact",
                "inspect_docs",
                "refresh_index",
                "adjust_bounds");
    }
}
