package contract;

import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class EnterpriseRetrievalBoundsContractTest {
    @Test
    void noResultCaseReturnsEmptyListWithThresholdAndBoundsApplied() {
        RetrievalControls controls = new RetrievalControls(0.75, 2, 128, 3, 3, 10, true, Set.of(), Set.of());

        assertThat(new RetrievalService().searchArtifacts("missing", null, null, controls)).isEmpty();
    }
}
