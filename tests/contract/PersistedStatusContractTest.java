package contract;

import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PersistedStatusContractTest {
    @Test
    void statusExposesCoherentArtifactAndGraphGenerationIds() {
        RetrievalStatus status = new RetrievalService().indexProject(java.nio.file.Path.of("."));

        assertThat(status.artifactGenerationId()).isEqualTo("artifacts-1");
        assertThat(status.graphGenerationId()).isEqualTo("graph-1");
        assertThat(status.freshness()).isEqualTo("CURRENT");
    }
}
