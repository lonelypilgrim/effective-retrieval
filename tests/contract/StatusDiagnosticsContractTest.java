package contract;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class StatusDiagnosticsContractTest {
    @Test
    void statusAndDiagnosticsShareCatalogBackedSerialization() {
        RetrievalService service = new RetrievalService();
        service.addDiagnostic(new Diagnostic("plugin.custom_unknown", DiagnosticSeverity.ERROR, "bad",
                List.of(), null, List.of(), null, "generation-1", "plugin"));

        assertThat(service.diagnostics(DiagnosticSeverity.WARN)).extracting(Diagnostic::code)
                .containsExactly("plugin.unknown_diagnostic_code");
        assertThat(service.status().freshness()).isEqualTo("NOT_INDEXED");
    }
}
