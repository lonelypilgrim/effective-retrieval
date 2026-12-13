package contract;

import io.effective.retrieval.core.api.contract.RetrievalEnvelope;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.runtime.diagnostics.DiagnosticsService;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RetrievalEnvelopeContractTest {
    @Test
    void envelopeCarriesGenerationDiagnosticsAndTruncationMetadata() {
        RetrievalEnvelope<Map<String, String>> envelope = RetrievalEnvelope.success(
                "artifacts-1", "graph-1", "CURRENT", Map.of("id", "java.class:F"));

        assertThat(envelope.generation().artifactGenerationId()).isEqualTo("artifacts-1");
        assertThat(envelope.truncated()).isFalse();
        assertThat(envelope.result()).containsEntry("id", "java.class:F");
    }

    @Test
    void unknownPluginDiagnosticCodesAreCatalogBacked() {
        Diagnostic diagnostic = new Diagnostic("plugin.custom_unknown", DiagnosticSeverity.ERROR, "bad",
                List.of(), null, List.of(), null, "generation-1", "plugin");

        Diagnostic normalized = new DiagnosticsService().normalize(diagnostic);

        assertThat(normalized.code()).isEqualTo("plugin.unknown_diagnostic_code");
        assertThat(normalized.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(normalized.message()).contains("plugin.custom_unknown");
    }
}
