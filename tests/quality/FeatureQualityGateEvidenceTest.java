package quality;

import io.effective.retrieval.core.api.model.ArtifactLinkEvidenceRecord;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FeatureQualityGateEvidenceTest {
    @Test
    void rejectsPartialEvidenceWithoutDiagnosticExplanation() {
        assertThatThrownBy(() -> new ArtifactLinkEvidenceRecord("quality-gate", "src/Test.java", 10, null,
                EvidencePrecision.FILE_LEVEL, Confidence.HEURISTIC, "could not locate exact declaration", List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("diagnostics");
    }
}
