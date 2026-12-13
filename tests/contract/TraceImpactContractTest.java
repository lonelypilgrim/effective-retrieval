package contract;

import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TraceImpactContractTest {
    @Test
    void traceAndImpactExposeStableNoResultAndCurrentStatus() {
        RetrievalService service = new RetrievalService();
        service.indexProject(Path.of("samples/sample-enterprise-app"));

        assertThat(service.tracePath("spring.bean:missing", "db.table:ORDERS").paths()).isEmpty();
        assertThat(service.impact("db.table:ORDERS").freshnessState().name()).isEqualTo("NOT_INDEXED");
        assertThat(service.impact("db.table:ORDERS").diagnostics())
                .extracting(diagnostic -> diagnostic.code())
                .containsExactly("impact.not_indexed");
    }
}
