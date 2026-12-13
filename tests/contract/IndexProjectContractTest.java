package contract;

import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class IndexProjectContractTest {
    @Test
    void indexProjectReportsNotIndexedBeforeIndexAndCurrentAfterIndex() {
        RetrievalService service = new RetrievalService();

        assertThat(service.status().freshness()).isEqualTo("NOT_INDEXED");
        service.indexProject(Path.of("samples/sample-enterprise-app"));
        assertThat(service.status().freshness()).isEqualTo("CURRENT");
    }
}
