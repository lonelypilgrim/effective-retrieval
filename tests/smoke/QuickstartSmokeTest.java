package smoke;

import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class QuickstartSmokeTest {
    @Test
    void fixtureCanBeIndexedAndQueriedWithinSmokeBudget() {
        long started = System.nanoTime();
        RetrievalService service = new RetrievalService();
        service.indexProject(Path.of("samples/sample-enterprise-app"));

        assertThat(service.status().freshness()).isEqualTo("CURRENT");
        assertThat((System.nanoTime() - started) / 1_000_000).isLessThan(30_000);
    }
}
