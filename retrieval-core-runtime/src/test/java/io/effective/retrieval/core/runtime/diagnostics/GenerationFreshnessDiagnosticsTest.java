package io.effective.retrieval.core.runtime.diagnostics;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class GenerationFreshnessDiagnosticsTest {
    @TempDir
    Path tempDir;

    @Test
    void persistsStableDiagnosticCodesForStaleGenerationRecovery() {
        Evidence evidence = new Evidence("runtime", "generation.properties", 1, 1, "stale", "freshness check",
                Confidence.EXACT);
        Diagnostic stale = new Diagnostic("generation.stale", DiagnosticSeverity.WARN, "Generation is stale",
                List.of(), "generation.properties", List.of(evidence), "Re-index project", "gen-1", "runtime");
        Path file = tempDir.resolve("diagnostics.txt");

        PersistedDiagnosticsStore store = new PersistedDiagnosticsStore();
        store.saveCodes(file, List.of(stale));

        assertThat(store.loadCodes(file)).containsExactly("generation.stale");
    }
}
